package jmri.jmrit.railops.swing;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultCellEditor;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.RowFilter;
import javax.swing.SwingWorker;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.config.SyncSettings;
import jmri.jmrit.railops.engine.ReconcileItem;
import jmri.jmrit.railops.engine.Reconciler;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.util.JmriJFrame;
import jmri.util.swing.JmriJOptionPane;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The first-run reconcile window: one tab each for cars and engines, a choice per item, and
 * Apply. Loading and applying run on worker threads.
 */
public class ReconcileFrame extends JmriJFrame {

    private final SummaryPanel _summary = new SummaryPanel(Bundle.getMessage("ReconcileHelp"));
    private final JTabbedPane _tabs = new JTabbedPane();
    private final JLabel _detailHeader = new JLabel(" ");
    private final ReconcileDetailModel _detailModel = new ReconcileDetailModel();
    private final JProgressBar _progress = new JProgressBar();
    private final JButton _linkAll = new JButton(Bundle.getMessage("ReconcileLinkAll"));
    private final JButton _createRailOps = new JButton(Bundle.getMessage("ReconcileCreateAllRailOps"));
    private final JButton _createJmri = new JButton(Bundle.getMessage("ReconcileCreateAllJmri"));
    private final JButton _skipAll = new JButton(Bundle.getMessage("ReconcileSkipAll"));
    private final JButton _mapping = new JButton(Bundle.getMessage("MappingOpen"));
    private final JButton _reload = new JButton(Bundle.getMessage("ReconcileReload"));
    private final JButton _cancel = new JButton(Bundle.getMessage("ReconcileCancel"));
    private final JButton _apply = new JButton(Bundle.getMessage("ReconcileApply"));
    private final List<ReconcileTableModel<?, ?, ?>> _models = new ArrayList<>();
    private final List<JTable> _tables = new ArrayList<>();
    private final Map<ReconcileItem.Status, StatCard> _cards = new EnumMap<>(ReconcileItem.Status.class);
    private ReconcileItem.Status _filter;
    private final AtomicBoolean _cancelled = new AtomicBoolean();

    private Reconciler.Plan _plan;
    private SwingWorker<?, ?> _worker;

    public ReconcileFrame() {
        super(Bundle.getMessage("ReconcileTitle"));
        setEscapeKeyClosesWindow(true);

        JPanel setAll = new JPanel(new FlowLayout(FlowLayout.LEFT));
        setAll.add(_linkAll);
        setAll.add(_createRailOps);
        setAll.add(_createJmri);
        setAll.add(_skipAll);
        setAll.add(_mapping);

        JTable detailTable = new JTable(_detailModel);
        detailTable.setRowSelectionAllowed(false);
        detailTable.setFocusable(false);
        ChangeRenderer detailRenderer = new ChangeRenderer(_detailModel::highlight);
        for (int c = 0; c < _detailModel.getColumnCount(); c++) {
            detailTable.getColumnModel().getColumn(c).setCellRenderer(detailRenderer);
        }
        detailTable.getColumnModel().getColumn(ReconcileDetailModel.RESULT_COLUMN).setPreferredWidth(260);
        JPanel detail = new JPanel(new BorderLayout());
        _detailHeader.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        detail.add(_detailHeader, BorderLayout.NORTH);
        detail.add(new JScrollPane(detailTable), BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, _tabs, detail);
        split.setResizeWeight(0.65);

        JPanel center = new JPanel(new BorderLayout());
        center.add(setAll, BorderLayout.NORTH);
        center.add(split, BorderLayout.CENTER);

        _progress.setStringPainted(true);
        _progress.setVisible(false);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(_progress);
        buttons.add(_cancel);
        buttons.add(_reload);
        buttons.add(_apply);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(_summary, BorderLayout.NORTH);
        getContentPane().add(center, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);

        _linkAll.addActionListener(e -> setAll(ReconcileItem.Status.MATCH, ReconcileItem.Action.MATCH));
        _createRailOps.addActionListener(e -> setAll(ReconcileItem.Status.JMRI_ONLY, ReconcileItem.Action.CREATE_IN_RAILOPS));
        _createJmri.addActionListener(e -> setAll(ReconcileItem.Status.RAILOPS_ONLY, ReconcileItem.Action.CREATE_IN_JMRI));
        _skipAll.addActionListener(e -> {
            int n = 0;
            for (ReconcileItem.Status s : ReconcileItem.Status.values()) {
                n += setAllQuiet(s, ReconcileItem.Action.SKIP);
            }
            showStatus(Bundle.getMessage("ReconcileSetAllDone", n));
        });
        _mapping.addActionListener(e -> {
            LookupMappingFrame frame = new LookupMappingFrame();
            frame.initComponents();
            frame.setLocationRelativeTo(this);
            frame.setVisible(true);
        });
        _reload.addActionListener(e -> load());
        _apply.addActionListener(e -> apply());
        _cancel.addActionListener(e -> {
            _cancelled.set(true);
            _cancel.setEnabled(false);
            showStatus(Bundle.getMessage("ReconcileCancelling"));
        });
        _tabs.addChangeListener(e -> {
            updateCards();
            showDetails();
        });
        _summary.setTop(buildCards());
        setBusy(true, false);
    }

    @Override
    public void initComponents() {
        setPreferredSize(new Dimension(900, 620));
        pack();
        load();
    }

    private void setBusy(boolean busy, boolean applying) {
        boolean ready = !busy && _plan != null;
        _linkAll.setEnabled(ready);
        _createRailOps.setEnabled(ready);
        _createJmri.setEnabled(ready);
        _skipAll.setEnabled(ready);
        _apply.setEnabled(ready);
        _reload.setEnabled(!busy);
        _cancel.setVisible(applying);
        _cancel.setEnabled(applying);
        _progress.setVisible(applying);
        for (JTable t : _tables) {
            t.setEnabled(!busy);
        }
    }

    private JPanel buildCards() {
        JPanel row = new JPanel();
        row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
        for (ReconcileItem.Status s : ReconcileItem.Status.values()) {
            Color color = s == ReconcileItem.Status.HELD ? ChangeRenderer.Highlight.WARN.color : null;
            // linked items are not listed, so their card only counts
            Runnable click = s == ReconcileItem.Status.LINKED ? null : () -> toggleFilter(s);
            StatCard card = new StatCard(ReconcileTableModel.statusLabel(s), color, click);
            _cards.put(s, card);
            if (row.getComponentCount() > 0) {
                row.add(Box.createHorizontalStrut(8));
            }
            row.add(card);
        }
        row.add(Box.createHorizontalGlue());
        return row;
    }

    /** Show the current tab's counts on the cards; drop a filter that now matches nothing. */
    private void updateCards() {
        int i = selectedTab();
        for (Map.Entry<ReconcileItem.Status, StatCard> e : _cards.entrySet()) {
            e.getValue().setCount(i < 0 ? 0 : _models.get(i).count(e.getKey()));
        }
        if (_filter != null && i >= 0 && _models.get(i).count(_filter) == 0) {
            setFilter(null);
        }
    }

    private void toggleFilter(ReconcileItem.Status status) {
        setFilter(_filter == status ? null : status);
    }

    private void setFilter(ReconcileItem.Status status) {
        _filter = status;
        _cards.forEach((s, card) -> card.setSelected(s == status));
        for (JTable t : _tables) {
            ((TableRowSorter<?>) t.getRowSorter()).sort();
        }
        showStatus(status == null ? " "
                : Bundle.getMessage("ReconcileFilterShowing", ReconcileTableModel.statusLabel(status)));
        showDetails();
    }

    private void showStatus(String message) {
        _summary.setStatus(message);
    }

    /** Refresh the pending line from the current choices in both tabs. */
    private void updatePending() {
        if (_plan == null) {
            _summary.setPending(" ", false);
            return;
        }
        int link = 0;
        int createRailOps = 0;
        int createJmri = 0;
        for (ReconcileTableModel<?, ?, ?> m : _models) {
            link += m.countAction(ReconcileItem.Action.MATCH);
            createRailOps += m.countAction(ReconcileItem.Action.CREATE_IN_RAILOPS);
            createJmri += m.countAction(ReconcileItem.Action.CREATE_IN_JMRI);
        }
        boolean any = link + createRailOps + createJmri > 0;
        _summary.setPending(any ? Bundle.getMessage("ReconcileSummaryPending", link, createRailOps, createJmri)
                : Bundle.getMessage("ReconcileSummaryNone"), any);
    }

    private int selectedTab() {
        int i = _tabs.getSelectedIndex();
        return i >= 0 && i < _models.size() ? i : -1;
    }

    private void setAll(ReconcileItem.Status status, ReconcileItem.Action action) {
        showStatus(Bundle.getMessage("ReconcileSetAllDone", setAllQuiet(status, action)));
    }

    private int setAllQuiet(ReconcileItem.Status status, ReconcileItem.Action action) {
        int i = selectedTab();
        return i < 0 ? 0 : _models.get(i).setAll(status, action);
    }

    private void showDetails() {
        int i = selectedTab();
        int row = i < 0 ? -1 : _tables.get(i).getSelectedRow();
        if (row < 0) {
            _detailHeader.setText(Bundle.getMessage("ReconcileSelectItem"));
            _detailModel.setItem(null);
            return;
        }
        ReconcileItem<?, ?, ?> item = _models.get(i).getItem(_tables.get(i).convertRowIndexToModel(row));
        _detailHeader.setText(ReconcileTableModel.header(item));
        _detailModel.setItem(item);
    }

    private Reconciler reconciler() {
        return new Reconciler(RailOpsClient.fromSettings(), new OperationsRoster(), SyncStateStore.getDefault(),
                SyncSettings.getDefault().isCommentSync());
    }

    void load() {
        if (_worker != null && !_worker.isDone()) {
            return;
        }
        _plan = null;
        setBusy(true, false);
        showStatus(Bundle.getMessage("ReconcileLoading"));
        SwingWorker<Reconciler.Plan, Void> worker = new SwingWorker<Reconciler.Plan, Void>() {
            @Override
            protected Reconciler.Plan doInBackground() throws Exception {
                return reconciler().load();
            }

            @Override
            protected void done() {
                try {
                    show(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    log.error("Could not load the reconcile", e.getCause());
                    showStatus(Bundle.getMessage("ReconcileLoadError", describe(e.getCause())));
                    setBusy(false, false);
                }
            }
        };
        _worker = worker;
        worker.execute();
    }

    void show(Reconciler.Plan plan) {
        _plan = plan;
        int selected = Math.max(0, _tabs.getSelectedIndex());
        _tabs.removeAll();
        _models.clear();
        _tables.clear();
        addTab(Bundle.getMessage("ReconcileCars"), new ReconcileTableModel<>(plan.getCars()));
        addTab(Bundle.getMessage("ReconcileLocomotives"), new ReconcileTableModel<>(plan.getLocomotives()));
        if (selected < _tabs.getTabCount()) {
            _tabs.setSelectedIndex(selected);
        }
        showStatus(" ");
        updateCards();
        updatePending();
        setBusy(false, false);
        showDetails();
    }

    private void addTab(String name, ReconcileTableModel<?, ?, ?> model) {
        JTable table = new JTable(model);
        TableRowSorter<TableModel> sorter = new TableRowSorter<>(model);
        sorter.setRowFilter(new RowFilter<TableModel, Integer>() {
            @Override
            public boolean include(Entry<? extends TableModel, ? extends Integer> entry) {
                return _filter == null || model.getItem(entry.getIdentifier()).getStatus() == _filter;
            }
        });
        table.setRowSorter(sorter);
        table.setRowHeight(table.getRowHeight() + 4);
        table.getColumnModel().getColumn(ReconcileTableModel.ACTION_COLUMN).setCellEditor(new ChoiceEditor(model));
        table.getColumnModel().getColumn(ReconcileTableModel.ACTION_COLUMN)
                .setCellRenderer(new ChangeRenderer(model::actionHighlight));
        table.getColumnModel().getColumn(ReconcileTableModel.DETAILS_COLUMN).setPreferredWidth(320);
        model.addTableModelListener(e -> {
            updatePending();
            showDetails();
        });
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showDetails();
            }
        });
        _models.add(model);
        _tables.add(table);
        _tabs.addTab(Bundle.getMessage("ReconcileTabCount", name, model.countOpen()), new JScrollPane(table));
    }

    /** A combo box holding only the choices allowed for the row being edited. */
    private static final class ChoiceEditor extends DefaultCellEditor {
        private final ReconcileTableModel<?, ?, ?> _model;

        ChoiceEditor(ReconcileTableModel<?, ?, ?> model) {
            super(new JComboBox<ReconcileTableModel.Choice>());
            _model = model;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected, int row, int column) {
            JComboBox<ReconcileTableModel.Choice> combo = (JComboBox<ReconcileTableModel.Choice>) getComponent();
            combo.setModel(new DefaultComboBoxModel<>(
                    _model.getChoices(table.convertRowIndexToModel(row)).toArray(new ReconcileTableModel.Choice[0])));
            return super.getTableCellEditorComponent(table, value, isSelected, row, column);
        }
    }

    void apply() {
        if (_plan == null || (_worker != null && !_worker.isDone())) {
            return;
        }
        for (JTable t : _tables) {
            if (t.isEditing()) {
                t.getCellEditor().stopCellEditing();
            }
        }
        int link = 0;
        int createRailOps = 0;
        int createJmri = 0;
        for (ReconcileTableModel<?, ?, ?> m : _models) {
            link += m.countAction(ReconcileItem.Action.MATCH);
            createRailOps += m.countAction(ReconcileItem.Action.CREATE_IN_RAILOPS);
            createJmri += m.countAction(ReconcileItem.Action.CREATE_IN_JMRI);
        }
        if (link + createRailOps + createJmri > 0 && JmriJOptionPane.showConfirmDialog(this,
                Bundle.getMessage("ReconcileConfirm", link, createRailOps, createJmri),
                Bundle.getMessage("ReconcileTitle"), JmriJOptionPane.OK_CANCEL_OPTION) != JmriJOptionPane.OK_OPTION) {
            return;
        }
        _cancelled.set(false);
        setBusy(true, true);
        Reconciler.Plan plan = _plan;
        SwingWorker<Reconciler.Result, int[]> worker = new SwingWorker<Reconciler.Result, int[]>() {
            @Override
            protected Reconciler.Result doInBackground() throws Exception {
                return reconciler().apply(plan, new Reconciler.Progress() {
                    @Override
                    public void progress(EntityType type, int done, int total) {
                        publish(new int[]{type.ordinal(), done, total});
                    }

                    @Override
                    public boolean isCancelled() {
                        return _cancelled.get();
                    }
                });
            }

            @Override
            protected void process(List<int[]> chunks) {
                int[] last = chunks.get(chunks.size() - 1);
                String kind = last[0] == EntityType.CAR.ordinal()
                        ? Bundle.getMessage("ReconcileCars") : Bundle.getMessage("ReconcileLocomotives");
                _progress.setMaximum(Math.max(1, last[2]));
                _progress.setValue(last[1]);
                if (!_cancelled.get()) {
                    showStatus(Bundle.getMessage("ReconcileApplying", kind, last[1], last[2]));
                }
            }

            @Override
            protected void done() {
                try {
                    report(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    log.error("Could not apply the reconcile", e.getCause());
                    JmriJOptionPane.showMessageDialog(ReconcileFrame.this,
                            Bundle.getMessage("ReconcileApplyError", describe(e.getCause())),
                            Bundle.getMessage("ErrorTitle"), JmriJOptionPane.ERROR_MESSAGE);
                }
                setBusy(false, false);
                load();
            }
        };
        _worker = worker;
        worker.execute();
    }

    private void report(Reconciler.Result result) {
        StringBuilder sb = new StringBuilder(Bundle.getMessage("ReconcileDone", result.getLinked(),
                result.getCreatedInRailOps(), result.getCreatedInJmri()));
        sb.append("\n\n").append(Bundle.getMessage(result.isComplete() ? "ReconcileFirstRunDone" : "ReconcileStopped"));
        if (!result.getFailures().isEmpty()) {
            StringBuilder lines = new StringBuilder();
            for (Reconciler.Failure f : result.getFailures()) {
                lines.append(Bundle.getMessage("ReconcileFailureLine", f.getLabel(), f.getMessage())).append('\n');
            }
            sb.append("\n\n").append(Bundle.getMessage("ReconcileFailures", result.getFailures().size(), lines));
        }
        JmriJOptionPane.showMessageDialog(this, sb.toString(), Bundle.getMessage("ReconcileTitle"),
                result.getFailures().isEmpty() ? JmriJOptionPane.INFORMATION_MESSAGE : JmriJOptionPane.WARNING_MESSAGE);
    }

    private static String describe(Throwable t) {
        if (t instanceof ApiException && ((ApiException) t).getProblem() != null) {
            String d = ((ApiException) t).getProblem().describe();
            if (d != null) {
                return d;
            }
        }
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    private static final Logger log = LoggerFactory.getLogger(ReconcileFrame.class);
}

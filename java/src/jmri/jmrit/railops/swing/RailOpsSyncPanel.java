package jmri.jmrit.railops.swing;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.text.DateFormat;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Predicate;

import javax.annotation.CheckForNull;
import javax.annotation.Nonnull;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.text.StyleConstants;

import jmri.InstanceManager;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.jmrit.railops.engine.ChangeTracker;
import jmri.jmrit.railops.engine.SyncService;
import jmri.jmrit.railops.engine.SyncStatus;
import jmri.util.ThreadingUtil;
import jmri.util.swing.JmriJOptionPane;
import jmri.util.swing.JmriPanel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The RailOps Sync window: status, Sync Now, the items that need a decision, and recent
 * conflicts. Every sync and choice goes through {@link SyncService}, off the EDT.
 */
public class RailOpsSyncPanel extends JmriPanel implements PropertyChangeListener {
    private final ApiUrlWarning _apiUrlWarning;
    private final JPanel _configWarningPanel = new JPanel();

    JButton openSettingsButton = new JButton(Bundle.getMessage("SettingsMenu"));
    JButton mapLookupsButton = new JButton(Bundle.getMessage("MappingOpen"));
    JButton reconcileButton = new JButton(Bundle.getMessage("ReconcileOpen"));
    JButton syncNowButton = new JButton(Bundle.getMessage("SyncNow"));
    JButton keepJmriButton = new JButton(Bundle.getMessage("SyncKeepJmri"));
    JButton keepRailOpsButton = new JButton(Bundle.getMessage("SyncKeepRailOps"));
    JButton deleteInJmriButton = new JButton(Bundle.getMessage("SyncDeleteInJmri"));
    JButton unlinkButton = new JButton(Bundle.getMessage("SyncUnlink"));

    private final WrappingText _syncStatus = new WrappingText(StyleConstants.ALIGN_CENTER);
    final AttentionModel attentionModel = new AttentionModel();
    final RecentModel recentModel = new RecentModel();
    final JTable attentionTable = new JTable(attentionModel);
    private final JTable _recentTable = new JTable(recentModel);
    private final JTabbedPane _tabs = new JTabbedPane();
    private final SyncService _service;
    private boolean _busy;
    /** What happened in this window since it opened, shown under the last sync line. */
    private String _note;
    @CheckForNull
    private SyncStatus _status;

    @Override
    public String getTitle() {
        return Bundle.getMessage("SyncTitle");
    }

    @Nonnull
    @Override
    public List<JMenu> getMenus() {
        var list = new ArrayList<JMenu>();
        var menu = new JMenu();
        menu.setText(Bundle.getMessage("SyncMenu"));
        menu.add(new OpenWebAppAction());
        menu.add(new RailOpsSettingsAction());
        list.add(menu);
        return list;
    }

    /**
     * The smallest size the window can be dragged to. Below it the table has no room and the
     * choice buttons are cut off. JMRI applies it when it opens the panel in its own window.
     */
    static final Dimension MINIMUM_SIZE = new Dimension(640, 420);

    @Override
    public Dimension getMinimumDimension() {
        return new Dimension(MINIMUM_SIZE);
    }

    public RailOpsSyncPanel() {
        this(SyncService.getDefault());
    }

    RailOpsSyncPanel(SyncService service) {
        super();
        _service = service;
        InstanceManager.getDefault(RailOpsXml.class);
        // JMRI starts the tracker at startup once a profile syncs; this covers the first session
        ChangeTracker.getDefault();

        setPreferredSize(new Dimension(820, 560));
        setLayout(new BorderLayout());

        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        _apiUrlWarning = new ApiUrlWarning();
        north.add(_apiUrlWarning);
        _configWarningPanel.setLayout(new BoxLayout(_configWarningPanel, BoxLayout.X_AXIS));
        var noApiKeyLabel = new JLabel(Bundle.getMessage("SyncApiKeyMissing"));
        noApiKeyLabel.setForeground(Color.RED);
        _configWarningPanel.add(noApiKeyLabel);
        _configWarningPanel.add(Box.createRigidArea(new Dimension(10, 0)));
        _configWarningPanel.add(openSettingsButton);
        north.add(_configWarningPanel);
        var statusPanel = new JPanel();
        statusPanel.setLayout(new BoxLayout(statusPanel, BoxLayout.X_AXIS));
        statusPanel.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        statusPanel.add(_syncStatus);
        north.add(statusPanel);
        add(north, BorderLayout.NORTH);

        attentionTable.getSelectionModel().setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        attentionTable.getSelectionModel().addListSelectionListener(e -> updateButtons());
        attentionTable.setAutoCreateRowSorter(true);
        int[] widths = {90, 80, 120, 500};
        for (int i = 0; i < widths.length; i++) {
            attentionTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        attentionTable.setDefaultRenderer(Object.class, new FullTextRenderer());
        _recentTable.setAutoCreateRowSorter(true);
        _recentTable.setDefaultRenderer(Object.class, new FullTextRenderer());
        JPanel attention = new JPanel(new BorderLayout());
        attention.add(new JScrollPane(attentionTable), BorderLayout.CENTER);
        JPanel choices = new JPanel(new FlowLayout(FlowLayout.LEADING));
        choices.add(keepJmriButton);
        choices.add(keepRailOpsButton);
        choices.add(Box.createHorizontalStrut(16));
        choices.add(deleteInJmriButton);
        choices.add(unlinkButton);
        attention.add(choices, BorderLayout.SOUTH);
        _tabs.addTab(Bundle.getMessage("SyncAttentionTab", 0), attention);
        _tabs.addTab(Bundle.getMessage("SyncRecentTab", 0), new JScrollPane(_recentTable));
        add(_tabs, BorderLayout.CENTER);

        // one row per action, in the order a new user takes them, each with a line saying what it does
        JPanel actions = new JPanel(new GridBagLayout());
        actions.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SyncActions")));
        addAction(actions, 0, mapLookupsButton, "MappingDescription");
        addAction(actions, 1, reconcileButton, "ReconcileDescription");
        addAction(actions, 2, syncNowButton, "SyncNowDescription");
        add(actions, BorderLayout.SOUTH);

        openSettingsButton.addActionListener(ae -> new RailOpsSettingsAction().actionPerformed(ae));
        mapLookupsButton.addActionListener(ae -> openMapping());
        reconcileButton.addActionListener(ae -> openReconcile());
        syncNowButton.addActionListener(ae -> syncNow());
        keepJmriButton.addActionListener(ae -> resolve(WinningSide.EXTERNAL));
        keepRailOpsButton.addActionListener(ae -> resolve(WinningSide.RAILOPS));
        deleteInJmriButton.addActionListener(ae -> settle(true));
        unlinkButton.addActionListener(ae -> settle(false));

        _busy = _service.isRunning();
        _syncStatus.setText(Bundle.getMessage(_busy ? "SyncRunning" : "SyncLoading"));
        refreshConfigWarning();
        refreshStatus();

        ApiSettings.getDefault().addPropertyChangeListener(this);
        _service.addPropertyChangeListener(this);
    }

    private static void addAction(JPanel panel, int row, JButton button, String descriptionKey) {
        var c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(4, 8, 4, 12);
        panel.add(button, c);

        var description = new WrappingText(StyleConstants.ALIGN_LEFT);
        description.setText(Bundle.getMessage(descriptionKey));
        c = new GridBagConstraints();
        c.gridx = 1;
        c.gridy = row;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(4, 0, 4, 8);
        panel.add(description, c);
    }

    private void refreshConfigWarning() {
        _configWarningPanel.setVisible(ApiSettings.getApiKey().isEmpty());
        updateButtons();
    }

    private void updateButtons() {
        boolean key = !ApiSettings.getApiKey().isEmpty();
        boolean reconciled = _status != null && _status.isReconciled();
        mapLookupsButton.setEnabled(key);
        reconcileButton.setEnabled(key);
        syncNowButton.setEnabled(key && reconciled && !_busy);
        boolean free = key && !_busy;
        keepJmriButton.setEnabled(free && anySelected(a -> a.getIssue() == SyncStatus.Issue.CONFLICT));
        keepRailOpsButton.setEnabled(keepJmriButton.isEnabled());
        deleteInJmriButton.setEnabled(free && anySelected(a -> a.getIssue() == SyncStatus.Issue.DELETED_IN_RAILOPS));
        unlinkButton.setEnabled(deleteInJmriButton.isEnabled());
    }

    private boolean anySelected(Predicate<SyncStatus.Attention> p) {
        return selected().stream().anyMatch(p);
    }

    private List<SyncStatus.Attention> selected() {
        List<SyncStatus.Attention> out = new ArrayList<>();
        for (int view : attentionTable.getSelectedRows()) {
            out.add(attentionModel.get(attentionTable.convertRowIndexToModel(view)));
        }
        return out;
    }

    /** Read the state again (after any queued sync or choice) and show it. */
    void refreshStatus() {
        _service.status().whenComplete((status, ex) -> ThreadingUtil.runOnGUIEventually(() -> {
            if (ex != null) {
                log.warn("Could not read the RailOps sync state", cause(ex));
                _syncStatus.setText(Bundle.getMessage("SyncFailed", describe(cause(ex))));
                return;
            }
            show(status);
        }));
    }

    private void show(SyncStatus status) {
        _status = status;
        attentionModel.setRows(status.getAttention());
        recentModel.setRows(status.getRecent());
        _tabs.setTitleAt(0, Bundle.getMessage("SyncAttentionTab", status.getAttention().size()));
        _tabs.setTitleAt(1, Bundle.getMessage("SyncRecentTab", status.getRecent().size()));
        if (_busy) {
            _syncStatus.setText(Bundle.getMessage("SyncRunning"));
        } else if (!status.isReconciled()) {
            _syncStatus.setText(Bundle.getMessage("SyncNeverRun"));
        } else {
            StringBuilder text = new StringBuilder();
            if (status.getLastSyncUtc() == null) {
                text.append(Bundle.getMessage("SyncNotYet"));
            } else if (status.getAccountName() == null) {
                text.append(Bundle.getMessage("SyncLastRunNoAccount", when(status.getLastSyncUtc())));
            } else {
                text.append(Bundle.getMessage("SyncLastRun", when(status.getLastSyncUtc()), status.getAccountName()));
            }
            text.append(' ').append(Bundle.getMessage("SyncLinkedCounts", status.getLinkedCars(),
                    status.getLinkedLocomotives()));
            if (_note != null) {
                text.append('\n').append(_note);
            }
            _syncStatus.setText(text.toString());
        }
        updateButtons();
    }

    private void syncNow() {
        _busy = true;
        _note = null;
        _syncStatus.setText(Bundle.getMessage("SyncRunning"));
        updateButtons();
        _service.syncNow().whenComplete((result, ex) -> ThreadingUtil.runOnGUIEventually(() -> {
            _busy = false;
            if (ex != null) {
                log.warn("RailOps sync failed", cause(ex));
                _note = Bundle.getMessage("SyncFailed", describe(cause(ex)));
            } else {
                _note = result.summary();
                if (!result.getProblems().isEmpty() || result.getOpenConflicts() > 0) {
                    _tabs.setSelectedIndex(0);
                }
            }
            refreshStatus();
        }));
    }

    private void resolve(WinningSide side) {
        List<CompletableFuture<Void>> work = new ArrayList<>();
        for (SyncStatus.Attention a : selected()) {
            if (a.getIssue() == SyncStatus.Issue.CONFLICT && a.getConflictId() != null) {
                work.add(_service.resolveConflict(a.getConflictId(), side));
            }
        }
        afterChoices(work);
    }

    private void settle(boolean deleteInJmri) {
        List<SyncStatus.Attention> items = new ArrayList<>();
        for (SyncStatus.Attention a : selected()) {
            if (a.getIssue() == SyncStatus.Issue.DELETED_IN_RAILOPS) {
                items.add(a);
            }
        }
        if (deleteInJmri && JmriJOptionPane.showConfirmDialog(this,
                Bundle.getMessage("SyncConfirmDelete", items.size()), Bundle.getMessage("SyncDeleteInJmri"),
                JmriJOptionPane.OK_CANCEL_OPTION, JmriJOptionPane.WARNING_MESSAGE) != JmriJOptionPane.OK_OPTION) {
            return;
        }
        List<CompletableFuture<Void>> work = new ArrayList<>();
        for (SyncStatus.Attention a : items) {
            work.add(_service.settleDeleted(a.getType(), a.getRailOpsId(), deleteInJmri));
        }
        afterChoices(work);
    }

    private void afterChoices(List<CompletableFuture<Void>> work) {
        if (work.isEmpty()) {
            return;
        }
        _busy = true;
        updateButtons();
        CompletableFuture.allOf(work.toArray(new CompletableFuture<?>[0]))
                .whenComplete((v, ex) -> ThreadingUtil.runOnGUIEventually(() -> {
                    _busy = false;
                    if (ex != null) {
                        log.warn("Could not save a RailOps Sync choice", cause(ex));
                        _note = Bundle.getMessage("SyncActionFailed", describe(cause(ex)));
                    } else {
                        _note = Bundle.getMessage("SyncChoiceSaved");
                    }
                    refreshStatus();
                }));
    }

    private static Throwable cause(Throwable t) {
        return t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
    }

    static String describe(Throwable t) {
        if (t instanceof ApiException && ((ApiException) t).getProblem() != null) {
            String d = ((ApiException) t).getProblem().describe();
            if (d != null) {
                return d;
            }
        }
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    /** @return an ISO-8601 UTC time in the user's locale, or the text itself if unreadable */
    static String when(@CheckForNull String utc) {
        if (utc == null) {
            return "";
        }
        try {
            return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date.from(Instant.parse(utc)));
        } catch (DateTimeParseException e) {
            return utc;
        }
    }

    private static String kind(EntityType type) {
        return Bundle.getMessage(type == EntityType.CAR ? "SyncKindCar" : "SyncKindLocomotive");
    }

    private static String side(@CheckForNull WinningSide side) {
        return Bundle.getMessage(side == WinningSide.EXTERNAL ? "SyncSideJmri" : "SyncSideRailOps");
    }

    private void openMapping() {
        LookupMappingFrame frame = new LookupMappingFrame();
        frame.initComponents();
        frame.setLocationRelativeTo(this);
        frame.setVisible(true);
    }

    private void openReconcile() {
        ReconcileFrame frame = new ReconcileFrame();
        frame.initComponents();
        frame.setLocationRelativeTo(this);
        frame.setVisible(true);
    }

    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        if (ApiSettings.API_KEY_PROPERTY_CHANGE.equals(evt.getPropertyName())) {
            refreshConfigWarning();
        }
        if (ApiSettings.API_URL_PROPERTY_CHANGE.equals(evt.getPropertyName())) {
            _apiUrlWarning.refresh();
        }
        if (SyncService.RUNNING.equals(evt.getPropertyName()) && Boolean.FALSE.equals(evt.getNewValue())) {
            refreshStatus(); // a sync started elsewhere, or this one, has finished
        }
    }

    @Override
    public void dispose() {
        super.dispose();
        ApiSettings.getDefault().removePropertyChangeListener(this);
        _service.removePropertyChangeListener(this);
    }

    /** Shows the whole value on hover, for text the column cuts off. */
    private static final class FullTextRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                boolean hasFocus, int row, int column) {
            Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            setToolTipText(value == null || value.toString().isEmpty() ? null : value.toString());
            return c;
        }
    }

    /** Items that need a decision or did not sync. */
    static final class AttentionModel extends AbstractTableModel {
        static final int ITEM = 0;
        static final int KIND = 1;
        static final int ISSUE = 2;
        static final int DETAIL = 3;
        private List<SyncStatus.Attention> _rows = List.of();

        void setRows(List<SyncStatus.Attention> rows) {
            _rows = rows;
            fireTableDataChanged();
        }

        SyncStatus.Attention get(int row) {
            return _rows.get(row);
        }

        @Override
        public int getRowCount() {
            return _rows.size();
        }

        @Override
        public int getColumnCount() {
            return 4;
        }

        @Override
        public String getColumnName(int column) {
            switch (column) {
                case ITEM:
                    return Bundle.getMessage("SyncColumnItem");
                case KIND:
                    return Bundle.getMessage("SyncColumnKind");
                case ISSUE:
                    return Bundle.getMessage("SyncColumnIssue");
                default:
                    return Bundle.getMessage("SyncColumnDetail");
            }
        }

        @Override
        public Object getValueAt(int row, int column) {
            SyncStatus.Attention a = _rows.get(row);
            switch (column) {
                case ITEM:
                    return a.getLabel();
                case KIND:
                    return kind(a.getType());
                case ISSUE:
                    return Bundle.getMessage("SyncIssue_" + a.getIssue().name());
                default:
                    return a.getDetail();
            }
        }
    }

    /** Resolved conflicts, newest first. */
    static final class RecentModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"SyncColumnWhen", "SyncColumnItem", "SyncColumnField",
                "SyncColumnKept", "SyncColumnReplaced", "SyncColumnDecidedBy"};
        private List<SyncStatus.Recent> _rows = List.of();

        void setRows(List<SyncStatus.Recent> rows) {
            _rows = rows;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return _rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return Bundle.getMessage(COLUMNS[column]);
        }

        @Override
        public Object getValueAt(int row, int column) {
            SyncStatus.Recent r = _rows.get(row);
            switch (column) {
                case 0:
                    return when(r.getResolvedUtc());
                case 1:
                    return r.getLabel();
                case 2:
                    return r.getField();
                case 3:
                    return Bundle.getMessage("SyncValueFrom", r.getKept(), side(r.getWinner()));
                case 4:
                    return r.getReplaced();
                default:
                    return Bundle.getMessage(r.isByUser() ? "SyncDecidedByUser" : "SyncDecidedByOwner");
            }
        }
    }

    private static final Logger log = LoggerFactory.getLogger(RailOpsSyncPanel.class);
}

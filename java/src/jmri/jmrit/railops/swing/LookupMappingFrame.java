package jmri.jmrit.railops.swing;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.engine.LookupMapper;
import jmri.jmrit.railops.engine.LookupMappingService;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.util.JmriJFrame;
import jmri.util.swing.JmriJOptionPane;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Maps JMRI roads, car types and engine models to RailOps lookups. One tab per kind; each
 * JMRI value in use can be mapped to an existing lookup, created in RailOps, or left unmapped.
 * Nothing is written until Save.
 */
public class LookupMappingFrame extends JmriJFrame {

    private final JLabel _status = new JLabel(" ");
    private final JTabbedPane _tabs = new JTabbedPane();
    private final JButton _createAll = new JButton(Bundle.getMessage("MappingCreateAll"));
    private final JButton _save = new JButton(Bundle.getMessage("MappingSave"));
    private final JButton _reload = new JButton(Bundle.getMessage("MappingReload"));
    private final List<LookupMappingTableModel> _models = new ArrayList<>();

    private String _installationId;
    private SwingWorker<?, ?> _worker;

    /** What a load returns. */
    static final class Loaded {
        final String installationId;
        final LookupMapper mapper;

        Loaded(String installationId, LookupMapper mapper) {
            this.installationId = installationId;
            this.mapper = mapper;
        }
    }

    public LookupMappingFrame() {
        super(Bundle.getMessage("MappingTitle"));
        setEscapeKeyClosesWindow(true);

        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        top.add(new JLabel(Bundle.getMessage("MappingHelp")), BorderLayout.NORTH);
        top.add(_status, BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(_createAll);
        buttons.add(_reload);
        buttons.add(_save);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(top, BorderLayout.NORTH);
        getContentPane().add(_tabs, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);

        _createAll.addActionListener(e -> createAllUnmatched());
        _save.addActionListener(e -> save());
        _reload.addActionListener(e -> load());
        setButtons(false);
    }

    @Override
    public void initComponents() {
        setPreferredSize(new Dimension(760, 520));
        pack();
        load();
    }

    private void setButtons(boolean enabled) {
        _createAll.setEnabled(enabled);
        _save.setEnabled(enabled);
        _reload.setEnabled(_worker == null || _worker.isDone());
    }

    private void showStatus(String message) {
        _status.setText(message);
    }

    /**
     * Load lookups, links and JMRI usage. Blocks, so call it off the EDT.
     *
     * @param client the API client
     * @param roster the JMRI roster
     * @return the loaded state
     * @throws ApiException         if a call fails
     * @throws IOException          if the sync state cannot be read
     * @throws InterruptedException if interrupted
     */
    static Loaded fetch(RailOpsClient client, OperationsRoster roster)
            throws ApiException, IOException, InterruptedException {
        SyncModels.Handshake h = client.handshake();
        if (!h.compatible) {
            throw new IOException(Bundle.getMessage("TestConnectionIncompatible",
                    RailOpsClient.PROTOCOL_VERSION, h.minSupportedProtocolVersion, h.protocolVersion));
        }
        String installationId = SyncStateStore.getDefault().getState().getInstallationId();
        Map<EntityType, List<LookupMapper.Lookup>> lookups = new EnumMap<>(EntityType.class);
        List<LookupMapper.Lookup> railroads = new ArrayList<>();
        client.getAllRailroads().forEach(r -> railroads.add(LookupMapper.Lookup.of(r)));
        lookups.put(EntityType.RAILROAD, railroads);
        List<LookupMapper.Lookup> types = new ArrayList<>();
        client.getAllCarTypes().forEach(t -> types.add(LookupMapper.Lookup.of(t)));
        lookups.put(EntityType.CAR_TYPE, types);
        List<LookupMapper.Lookup> models = new ArrayList<>();
        client.getAllLocomotiveModels().forEach(m -> models.add(LookupMapper.Lookup.of(m)));
        lookups.put(EntityType.LOCOMOTIVE_MODEL, models);
        List<SyncModels.Link> links = new ArrayList<>();
        for (EntityType type : LookupMapper.TYPES) {
            links.addAll(client.getAllLinks(installationId, type));
        }
        return new Loaded(installationId, new LookupMapper(lookups, links, roster.lookupUsage()));
    }

    void load() {
        if (_worker != null && !_worker.isDone()) {
            return;
        }
        setButtons(false);
        showStatus(Bundle.getMessage("MappingLoading"));
        SwingWorker<Loaded, Void> worker = new SwingWorker<Loaded, Void>() {
            @Override
            protected Loaded doInBackground() throws Exception {
                return fetch(RailOpsClient.fromSettings(), new OperationsRoster());
            }

            @Override
            protected void done() {
                try {
                    show(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    log.error("Could not load lookup mappings", e.getCause());
                    showStatus(Bundle.getMessage("MappingLoadError", describe(e.getCause())));
                    setButtons(false);
                }
            }
        };
        _worker = worker;
        worker.execute();
    }

    void show(Loaded loaded) {
        _installationId = loaded.installationId;
        int selected = Math.max(0, _tabs.getSelectedIndex());
        _tabs.removeAll();
        _models.clear();
        for (EntityType type : LookupMapper.TYPES) {
            LookupMappingTableModel model = new LookupMappingTableModel(loaded.mapper, type);
            _models.add(model);
            JTable table = new JTable(model);
            table.setAutoCreateRowSorter(true);
            table.setRowHeight(table.getRowHeight() + 4);
            JComboBox<LookupMappingTableModel.Choice> combo = new JComboBox<>(
                    model.getOptions().toArray(new LookupMappingTableModel.Choice[0]));
            table.getColumnModel().getColumn(LookupMappingTableModel.CHOICE_COLUMN)
                    .setCellEditor(new DefaultCellEditor(combo));
            table.getColumnModel().getColumn(LookupMappingTableModel.USAGE_COLUMN).setMaxWidth(80);
            _tabs.addTab(tabTitle(loaded.mapper, type), new JScrollPane(table));
        }
        if (selected < _tabs.getTabCount()) {
            _tabs.setSelectedIndex(selected);
        }
        showStatus(" ");
        setButtons(true);
    }

    private static String tabTitle(LookupMapper mapper, EntityType type) {
        int unmapped = mapper.countUnmapped(type);
        String name = LookupMappingService.typeName(type);
        return unmapped == 0 ? name : Bundle.getMessage("MappingTabUnmapped", name, unmapped);
    }

    private void createAllUnmatched() {
        int i = _tabs.getSelectedIndex();
        if (i >= 0 && i < _models.size()) {
            int n = _models.get(i).createAllUnmatched();
            showStatus(Bundle.getMessage("MappingCreateAllDone", n));
        }
    }

    void save() {
        List<LookupMappingService.Change> changes = new ArrayList<>();
        for (LookupMappingTableModel m : _models) {
            changes.addAll(m.getChanges());
        }
        if (changes.isEmpty()) {
            showStatus(Bundle.getMessage("MappingNothingToSave"));
            return;
        }
        long creates = changes.stream().filter(c -> c.getAction() == LookupMappingService.Action.CREATE).count();
        if (creates > 0 && JmriJOptionPane.showConfirmDialog(this,
                Bundle.getMessage("MappingConfirmCreate", creates, changes.size()),
                Bundle.getMessage("MappingTitle"), JmriJOptionPane.OK_CANCEL_OPTION) != JmriJOptionPane.OK_OPTION) {
            return;
        }
        setButtons(false);
        showStatus(Bundle.getMessage("MappingSaving"));
        String installationId = _installationId;
        SwingWorker<List<LookupMappingService.Failure>, Void> worker =
                new SwingWorker<List<LookupMappingService.Failure>, Void>() {
            @Override
            protected List<LookupMappingService.Failure> doInBackground() throws Exception {
                OperationsRoster roster = new OperationsRoster();
                LookupMappingService service = new LookupMappingService(
                        LookupMappingService.Api.of(RailOpsClient.fromSettings()),
                        new LookupMappingService.ModelInfo() {
                            @Override
                            public String type(String model) {
                                return roster.getModelType(model);
                            }

                            @Override
                            public String horsepower(String model) {
                                return roster.getModelHorsepower(model);
                            }
                        });
                return service.apply(installationId, changes);
            }

            @Override
            protected void done() {
                try {
                    List<LookupMappingService.Failure> failures = get();
                    if (!failures.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (LookupMappingService.Failure f : failures) {
                            sb.append(Bundle.getMessage("MappingFailureLine",
                                    LookupMappingService.typeName(f.getRow().getType()),
                                    f.getRow().getJmriValue(), f.getMessage())).append('\n');
                        }
                        JmriJOptionPane.showMessageDialog(LookupMappingFrame.this,
                                Bundle.getMessage("MappingFailures", failures.size(), sb.toString()),
                                Bundle.getMessage("ErrorTitle"), JmriJOptionPane.ERROR_MESSAGE);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    log.error("Could not save lookup mappings", e.getCause());
                    JmriJOptionPane.showMessageDialog(LookupMappingFrame.this,
                            Bundle.getMessage("MappingSaveError", describe(e.getCause())),
                            Bundle.getMessage("ErrorTitle"), JmriJOptionPane.ERROR_MESSAGE);
                }
                load();
            }
        };
        _worker = worker;
        worker.execute();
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

    private static final Logger log = LoggerFactory.getLogger(LookupMappingFrame.class);
}

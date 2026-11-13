package jmri.jmrit.railops.swing;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.operations.setup.Control;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.jmrit.railops.config.SyncSettings;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.engine.ChangeTracker;
import jmri.jmrit.railops.engine.SyncEngine;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.util.swing.JmriJOptionPane;
import jmri.util.swing.JmriPanel;
import org.slf4j.LoggerFactory;

import javax.annotation.Nonnull;
import javax.swing.*;
import javax.swing.text.StyleConstants;
import java.awt.*;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.ExecutionException;
import java.util.ArrayList;
import java.util.List;

/**
 * The RailOps Sync window.
 * <p>
 * Roster counts, the mapping and reconcile windows, and Sync Now. The full Sync window
 * (pending items, conflicts, schedule) is step 9 of
 * {@code docs/plans/2026-11-12-railops-sync-addon-rewrite.md}.
 */
public class RailOpsSyncPanel extends JmriPanel implements PropertyChangeListener {
    private final ApiUrlWarning _apiUrlWarning;
    private final JPanel _configWarningPanel = new JPanel();

    JButton refreshCountsButton = new JButton(Bundle.getMessage("SyncRefreshCounts"));
    JButton openSettingsButton = new JButton(Bundle.getMessage("SettingsMenu"));
    JButton mapLookupsButton = new JButton(Bundle.getMessage("MappingOpen"));
    JButton reconcileButton = new JButton(Bundle.getMessage("ReconcileOpen"));
    JButton syncNowButton = new JButton(Bundle.getMessage("SyncNow"));
    private final WrappingText _syncStatus = new WrappingText(StyleConstants.ALIGN_CENTER);
    private boolean _syncing;

    private final JLabel localLocomotiveCountLabel = new JLabel("0");
    private final JLabel localCarCountLabel = new JLabel("0");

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

    public RailOpsSyncPanel() {
        super();

        InstanceManager.getDefault(RailOpsXml.class);
        // TODO step 9: start the tracker with JMRI, not with this window
        ChangeTracker.getDefault();

        setSize(new Dimension(Control.panelWidth700, Control.panelHeight400));
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

        _apiUrlWarning = new ApiUrlWarning();
        add(_apiUrlWarning);

        _configWarningPanel.setLayout(new BoxLayout(_configWarningPanel, BoxLayout.X_AXIS));
        var noApiKeyLabel = new JLabel(Bundle.getMessage("SyncApiKeyMissing"));
        noApiKeyLabel.setForeground(Color.RED);
        _configWarningPanel.add(noApiKeyLabel);
        _configWarningPanel.add(Box.createRigidArea(new Dimension(10, 0)));
        _configWarningPanel.add(openSettingsButton);
        add(_configWarningPanel);

        var statusPanel = new JPanel();
        statusPanel.setLayout(new BoxLayout(statusPanel, BoxLayout.X_AXIS));
        statusPanel.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        statusPanel.add(_syncStatus);
        add(statusPanel);

        JPanel panelCountSummary = new JPanel();
        panelCountSummary.setLayout(new GridBagLayout());
        panelCountSummary.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SyncRosterSummary")));

        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncLocomotives")), 1, 0);
        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncCars")), 2, 0);

        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncLocalRoster")), 0, 1);
        UiHelper.addItemToGrid(panelCountSummary, localLocomotiveCountLabel, 1, 1);
        UiHelper.addItemToGrid(panelCountSummary, localCarCountLabel, 2, 1);
        UiHelper.addItemToGrid(panelCountSummary, refreshCountsButton, 3, 1);

        add(panelCountSummary);

        // one row per action, in the order a new user takes them, each with a line saying what it does
        JPanel panelActions = new JPanel(new GridBagLayout());
        panelActions.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SyncActions")));
        addAction(panelActions, 0, mapLookupsButton, "MappingDescription");
        addAction(panelActions, 1, reconcileButton, "ReconcileDescription");
        addAction(panelActions, 2, syncNowButton, "SyncNowDescription");
        add(panelActions);

        openSettingsButton.addActionListener(ae -> new RailOpsSettingsAction().actionPerformed(ae));
        refreshCountsButton.addActionListener(ae -> refreshLocalRoster());
        mapLookupsButton.addActionListener(ae -> openMapping());
        reconcileButton.addActionListener(ae -> openReconcile());
        syncNowButton.addActionListener(ae -> syncNow());

        refreshLocalRoster();
        refreshConfigWarning();
        refreshSyncStatus();

        ApiSettings.getDefault().addPropertyChangeListener(this);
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
        boolean noKey = ApiSettings.getApiKey().isEmpty();
        _configWarningPanel.setVisible(noKey);
        mapLookupsButton.setEnabled(!noKey);
        reconcileButton.setEnabled(!noKey);
        syncNowButton.setEnabled(!noKey && !_syncing);
    }

    private void refreshSyncStatus() {
        try {
            boolean reconciled = SyncStateStore.getDefault().getState().getCursor() != null;
            setStatus(Bundle.getMessage(reconciled ? "SyncReady" : "SyncNeverRun"));
        } catch (IOException e) {
            setStatus(Bundle.getMessage("SyncFailed", e.getMessage()));
        }
    }

    private void syncNow() {
        _syncing = true;
        refreshConfigWarning();
        setStatus(Bundle.getMessage("SyncRunning"));
        SyncEngine engine = new SyncEngine(RailOpsClient.fromSettings(), new OperationsRoster(),
                SyncStateStore.getDefault(), SyncSettings.getDefault().isCommentSync(), ChangeTracker.getDefault());
        new SwingWorker<SyncEngine.Result, Void>() {
            @Override
            protected SyncEngine.Result doInBackground() throws Exception {
                return engine.run();
            }

            @Override
            protected void done() {
                _syncing = false;
                refreshConfigWarning();
                refreshLocalRoster();
                try {
                    SyncEngine.Result result = get();
                    setStatus(Bundle.getMessage("SyncFinished",
                            DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date())) + " "
                            + result.summary());
                    if (!result.getProblems().isEmpty()) {
                        JmriJOptionPane.showMessageDialog(RailOpsSyncPanel.this,
                                SyncEngine.describe(result.getProblems()), Bundle.getMessage("SyncProblemsTitle"),
                                JmriJOptionPane.WARNING_MESSAGE);
                    }
                } catch (ExecutionException e) {
                    log.warn("RailOps sync failed", e.getCause());
                    setStatus(Bundle.getMessage("SyncFailed", describe(e.getCause())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }

    private void setStatus(String text) {
        _syncStatus.setText(text);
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

    private void refreshLocalRoster() {
        int locomotiveCount = InstanceManager.getDefault(EngineManager.class).getNumEntries();
        int carCount = InstanceManager.getDefault(CarManager.class).getNumEntries();

        localLocomotiveCountLabel.setText(Integer.toString(locomotiveCount));
        localCarCountLabel.setText(Integer.toString(carCount));
    }

    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        if (evt.getPropertyName().equals(ApiSettings.API_KEY_PROPERTY_CHANGE)) {
            refreshConfigWarning();
        }
        if (evt.getPropertyName().equals(ApiSettings.API_URL_PROPERTY_CHANGE)) {
            log.debug("API URL changed; refreshing warning");
            _apiUrlWarning.refresh();
        }
    }

    @Override
    public void dispose() {
        super.dispose();

        ApiSettings.getDefault().removePropertyChangeListener(this);
    }

    private final static org.slf4j.Logger log = LoggerFactory.getLogger(RailOpsSyncPanel.class);

}

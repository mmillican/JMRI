package jmri.jmrit.railops.swing;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.operations.setup.Control;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.util.swing.JmriPanel;
import org.slf4j.LoggerFactory;

import javax.annotation.Nonnull;
import javax.swing.*;
import java.awt.*;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.List;

/**
 * The RailOps Sync window.
 * <p>
 * Sync itself is being rebuilt against the RailOps sync API (see
 * {@code docs/plans/2026-11-12-railops-sync-addon-rewrite.md}). Until then this
 * window only shows the local roster counts.
 */
public class RailOpsSyncPanel extends JmriPanel implements PropertyChangeListener {
    private final ApiUrlWarning _apiUrlWarning;
    private final JPanel _configWarningPanel = new JPanel();

    JButton refreshCountsButton = new JButton(Bundle.getMessage("SyncRefreshCounts"));
    JButton openSettingsButton = new JButton(Bundle.getMessage("SettingsMenu"));
    JButton mapLookupsButton = new JButton(Bundle.getMessage("MappingOpen"));
    JButton reconcileButton = new JButton(Bundle.getMessage("ReconcileOpen"));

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

        setSize(new Dimension(Control.panelWidth700, Control.panelHeight300));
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

        var notAvailablePanel = new JPanel();
        notAvailablePanel.add(new JLabel(Bundle.getMessage("SyncNotAvailable")));
        add(notAvailablePanel);

        JPanel panelCountSummary = new JPanel();
        panelCountSummary.setLayout(new GridBagLayout());
        panelCountSummary.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SyncRosterSummary")));

        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncLocomotives")), 1, 0);
        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncCars")), 2, 0);

        UiHelper.addItemToGrid(panelCountSummary, new JLabel(Bundle.getMessage("SyncLocalRoster")), 0, 1);
        UiHelper.addItemToGrid(panelCountSummary, localLocomotiveCountLabel, 1, 1);
        UiHelper.addItemToGrid(panelCountSummary, localCarCountLabel, 2, 1);

        add(panelCountSummary);

        JPanel panelActions = new JPanel();
        panelActions.setLayout(new GridBagLayout());
        panelActions.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SyncActions")));
        UiHelper.addItemToGrid(panelActions, refreshCountsButton, 0, 0);
        UiHelper.addItemToGrid(panelActions, mapLookupsButton, 1, 0);
        UiHelper.addItemToGrid(panelActions, reconcileButton, 2, 0);
        add(panelActions);

        openSettingsButton.addActionListener(ae -> new RailOpsSettingsAction().actionPerformed(ae));
        refreshCountsButton.addActionListener(ae -> refreshLocalRoster());
        mapLookupsButton.addActionListener(ae -> openMapping());
        reconcileButton.addActionListener(ae -> openReconcile());

        refreshLocalRoster();
        refreshConfigWarning();

        ApiSettings.getDefault().addPropertyChangeListener(this);
    }

    private void refreshConfigWarning() {
        boolean noKey = ApiSettings.getApiKey().isEmpty();
        _configWarningPanel.setVisible(noKey);
        mapLookupsButton.setEnabled(!noKey);
        reconcileButton.setEnabled(!noKey);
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

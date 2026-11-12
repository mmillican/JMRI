package jmri.jmrit.railops.swing;

import jmri.InstanceManager;
import jmri.jmrit.operations.setup.Control;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.Version;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.util.swing.JmriJOptionPane;
import jmri.util.swing.JmriPanel;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.net.URI;

public class RailOpsSettingsPanel extends JmriPanel {
    final RailOpsXml _railOpsConfig;

    private final ApiUrlWarning _apiUrlWarning;

    JButton saveApiSettingsButton = new JButton(Bundle.getMessage("SettingsSave"));
    JButton resetApiUrlButton = new JButton(Bundle.getMessage("SettingsResetUrl"));
    JButton openWebsiteButton = new JButton(Bundle.getMessage("SettingsSignup"));

    JTextField apiKeyTextField = new JTextField(25);

    JTextField apiUrlTextField = new JTextField(25);

    @Override
    public String getTitle() {
        return Bundle.getMessage("SettingsTitle");
    }

    public RailOpsSettingsPanel() {
        super();

        _railOpsConfig = InstanceManager.getDefault(RailOpsXml.class);

        apiUrlTextField.setText(ApiSettings.getApiUrl());
        apiKeyTextField.setText(ApiSettings.getApiKey());

        setSize(new Dimension(Control.panelWidth500, Control.panelHeight400));
        setMinimumSize(new Dimension(Control.panelWidth500, Control.panelHeight400));
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

        var accountMessagePanel = new JPanel();
        accountMessagePanel.setLayout(new BoxLayout(accountMessagePanel, BoxLayout.Y_AXIS));
        var signupMessageLabel = new JLabel(Bundle.getMessage("SettingsSignupMessage", Bundle.getMessage("signup.url")));

        _apiUrlWarning = new ApiUrlWarning();
        add(_apiUrlWarning);

        accountMessagePanel.add(signupMessageLabel);
        accountMessagePanel.add(openWebsiteButton);
        accountMessagePanel.setAlignmentX(Component.CENTER_ALIGNMENT);
        accountMessagePanel.setBorder(BorderFactory.createEmptyBorder(10, 20, 10, 20));
        add(accountMessagePanel);

        var apiSettingsPanel = new JPanel();
        apiSettingsPanel.setLayout(new GridBagLayout());
        apiSettingsPanel.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage("SettingsApi")));

        var apiUrlLabel = new JLabel(Bundle.getMessage("SettingsApiUrl"));
        apiUrlLabel.setLabelFor(apiUrlTextField);
        UiHelper.addItemToGrid(apiSettingsPanel, apiUrlLabel, 0, 0);
        UiHelper.addItemToGrid(apiSettingsPanel, apiUrlTextField, 1, 0);
        UiHelper.addItemToGrid(apiSettingsPanel, resetApiUrlButton, 2, 0);

        var apiKeyLabel = new JLabel(Bundle.getMessage("SettingsApiKey"));
        apiKeyLabel.setLabelFor(apiKeyTextField);
        UiHelper.addItemToGrid(apiSettingsPanel, apiKeyLabel, 0, 1);
        UiHelper.addItemToGrid(apiSettingsPanel, apiKeyTextField, 1, 1);

        UiHelper.addItemToGrid(apiSettingsPanel, saveApiSettingsButton, 1, 2);

        add(apiSettingsPanel);

        var appInfoPanel = new JPanel();
        appInfoPanel.setLayout(new GridBagLayout());
        appInfoPanel.add(new JLabel(Bundle.getMessage("SettingsVersion", Version.getVersion())));
        add(appInfoPanel);

        openWebsiteButton.addActionListener((ActionEvent ae) -> {
            try {
                Desktop.getDesktop().browse(new URI(Bundle.getMessage("signup.url")));
            } catch (Exception e) {
                log.error("Could not open the RailOps website", e);
            }
        });
        saveApiSettingsButton.addActionListener((ActionEvent ae) -> saveApiSettings());
        resetApiUrlButton.addActionListener((ActionEvent ae) -> resetApiUrl());
    }

    private void writeSettings() {
        try {
            _railOpsConfig.save();

            JmriJOptionPane.showMessageDialogNonModal(
                    this,
                    Bundle.getMessage("SettingsSaved"),
                    Bundle.getMessage("SettingsSavedTitle"),
                    JmriJOptionPane.INFORMATION_MESSAGE,
                    null
            );
        } catch (IOException e) {
            log.error("Error writing RailOps settings", e);

            JmriJOptionPane.showMessageDialogNonModal(
                    this,
                    Bundle.getMessage("SettingsSaveError"),
                    Bundle.getMessage("ErrorTitle"),
                    JmriJOptionPane.ERROR_MESSAGE,
                    null
            );
        }
    }

    private void saveApiSettings() {
        log.debug("saving api settings");

        ApiSettings.setApiUrl(apiUrlTextField.getText());
        ApiSettings.setApiKey(apiKeyTextField.getText());

        writeSettings();
        _apiUrlWarning.refresh();
    }

    private void resetApiUrl() {
        log.debug("Resetting API URL...");

        apiUrlTextField.setText(ApiSettings.DEFAULT_API_URL);
    }

    private final static org.slf4j.Logger log = LoggerFactory.getLogger(RailOpsSettingsPanel.class);
}

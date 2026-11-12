package jmri.jmrit.railops.swing;

import java.awt.Color;
import java.awt.Desktop;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ExecutionException;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingWorker;
import javax.swing.UIManager;

import jmri.InstanceManager;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.Version;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.jmrit.railops.config.SyncSettings;
import jmri.swing.PreferencesPanel;
import jmri.util.swing.JmriJOptionPane;

import org.openide.util.lookup.ServiceProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The "RailOps Sync" pane in JMRI's preferences: API key, Test Connection, sync
 * options and, under Advanced, the API URL. Saves to {@code <profile>/railops/railops.xml}.
 */
@ServiceProvider(service = PreferencesPanel.class)
public class RailOpsPreferencesPanel extends JPanel implements PreferencesPanel {

    /** The preferences item this pane is listed under. */
    public static final String PREFERENCES_ITEM = "RAILOPS"; // NOI18N

    private static final Color OK_COLOR = new Color(0, 128, 0);
    private static final Color ERROR_COLOR = Color.RED;

    final JPasswordField apiKeyField = new JPasswordField(30);
    final JCheckBox showKeyCheckBox = new JCheckBox(Bundle.getMessage("SettingsShowKey"));
    final JButton testConnectionButton = new JButton(Bundle.getMessage("TestConnection"));
    final JLabel testResultLabel = new JLabel(" ");
    final JSpinner intervalSpinner = new JSpinner(new SpinnerNumberModel(
            SyncSettings.DEFAULT_INTERVAL_MINUTES, SyncSettings.MIN_INTERVAL_MINUTES,
            SyncSettings.MAX_INTERVAL_MINUTES, 5));
    final JCheckBox commentSyncCheckBox = new JCheckBox(Bundle.getMessage("SettingsCommentSync"));
    final JTextField apiUrlField = new JTextField(30);
    final JButton resetUrlButton = new JButton(Bundle.getMessage("SettingsResetUrl"));
    final JLabel urlProblemLabel = new JLabel(" ");
    private final ApiUrlWarning _apiUrlWarning = new ApiUrlWarning();
    private final char _echoChar;

    private SwingWorker<ConnectionCheck.Result, Void> _testWorker;

    public RailOpsPreferencesPanel() {
        super();
        _echoChar = apiKeyField.getEchoChar();
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

        add(_apiUrlWarning);
        add(buildAccountPanel());
        add(buildConnectionPanel());
        add(buildSyncPanel());
        add(buildAdvancedPanel());

        JPanel versionPanel = new JPanel();
        versionPanel.add(new JLabel(Bundle.getMessage("SettingsVersion", Version.getVersion())));
        add(versionPanel);

        showKeyCheckBox.addActionListener(e ->
                apiKeyField.setEchoChar(showKeyCheckBox.isSelected() ? (char) 0 : _echoChar));
        testConnectionButton.addActionListener(e -> testConnection());
        resetUrlButton.addActionListener(e -> {
            apiUrlField.setText(ApiSettings.DEFAULT_API_URL);
            updateUrlProblem();
        });
        apiUrlField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                updateUrlProblem();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                updateUrlProblem();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                updateUrlProblem();
            }
        });

        loadFields();
    }

    private JPanel buildAccountPanel() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
        p.add(new JLabel(Bundle.getMessage("SettingsSignupMessage", Bundle.getMessage("signup.url"))));
        JButton signup = new JButton(Bundle.getMessage("SettingsSignup"));
        signup.addActionListener(e -> openSignup());
        p.add(signup);
        return p;
    }

    private JPanel buildConnectionPanel() {
        JPanel p = titled("SettingsConnection");
        JLabel keyLabel = new JLabel(Bundle.getMessage("SettingsApiKey"));
        keyLabel.setLabelFor(apiKeyField);
        addRow(p, 0, keyLabel, apiKeyField, showKeyCheckBox);
        addRow(p, 1, null, testConnectionButton, null);
        addWide(p, 2, testResultLabel);
        return p;
    }

    private JPanel buildSyncPanel() {
        JPanel p = titled("SettingsSync");
        JLabel intervalLabel = new JLabel(Bundle.getMessage("SettingsInterval"));
        intervalLabel.setLabelFor(intervalSpinner);
        addRow(p, 0, intervalLabel, intervalSpinner, new JLabel(Bundle.getMessage("SettingsMinutes")));
        commentSyncCheckBox.setToolTipText(Bundle.getMessage("SettingsCommentSyncTip"));
        addWide(p, 1, commentSyncCheckBox);
        return p;
    }

    private JPanel buildAdvancedPanel() {
        JPanel p = titled("SettingsAdvanced");
        JLabel urlLabel = new JLabel(Bundle.getMessage("SettingsApiUrl"));
        urlLabel.setLabelFor(apiUrlField);
        addRow(p, 0, urlLabel, apiUrlField, resetUrlButton);
        urlProblemLabel.setForeground(ERROR_COLOR);
        addWide(p, 1, urlProblemLabel);
        return p;
    }

    private static JPanel titled(String key) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createTitledBorder(Bundle.getMessage(key)));
        return p;
    }

    private static void addRow(JPanel p, int row, JComponent label, JComponent field, JComponent extra) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.insets = new Insets(3, 5, 3, 5);
        c.anchor = GridBagConstraints.LINE_START;
        if (label != null) {
            c.gridx = 0;
            p.add(label, c);
        }
        c.gridx = 1;
        c.fill = field instanceof JButton ? GridBagConstraints.NONE : GridBagConstraints.HORIZONTAL;
        c.weightx = 1.0;
        p.add(field, c);
        if (extra != null) {
            c.gridx = 2;
            c.fill = GridBagConstraints.NONE;
            c.weightx = 0;
            p.add(extra, c);
        }
    }

    private static void addWide(JPanel p, int row, JComponent component) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = row;
        c.gridwidth = 3;
        c.insets = new Insets(3, 5, 3, 5);
        c.anchor = GridBagConstraints.LINE_START;
        c.fill = GridBagConstraints.HORIZONTAL;
        p.add(component, c);
    }

    /** Copy the saved settings into the fields. */
    final void loadFields() {
        apiKeyField.setText(ApiSettings.getApiKey());
        apiUrlField.setText(ApiSettings.getApiUrl());
        intervalSpinner.setValue(SyncSettings.getDefault().getIntervalMinutes());
        commentSyncCheckBox.setSelected(SyncSettings.getDefault().isCommentSync());
        updateUrlProblem();
    }

    private String keyText() {
        return new String(apiKeyField.getPassword()).trim();
    }

    private String urlText() {
        return apiUrlField.getText().trim();
    }

    private int intervalValue() {
        return ((Number) intervalSpinner.getValue()).intValue();
    }

    private void updateUrlProblem() {
        String problem = ConnectionCheck.validateUrl(urlText());
        urlProblemLabel.setText(problem == null ? " " : problem);
    }

    private void openSignup() {
        try {
            Desktop.getDesktop().browse(new URI(Bundle.getMessage("signup.url")));
        } catch (Exception e) {
            log.error("Could not open the RailOps website", e);
        }
    }

    /** Check the key and URL as typed, without saving them. */
    void testConnection() {
        if (_testWorker != null && !_testWorker.isDone()) {
            return;
        }
        String url = urlText();
        String key = keyText();
        testConnectionButton.setEnabled(false);
        showResult(Bundle.getMessage("TestConnectionRunning"), UIManager.getColor("Label.foreground"));

        _testWorker = new SwingWorker<ConnectionCheck.Result, Void>() {
            @Override
            protected ConnectionCheck.Result doInBackground() throws Exception {
                return ConnectionCheck.check(url, key);
            }

            @Override
            protected void done() {
                testConnectionButton.setEnabled(true);
                try {
                    ConnectionCheck.Result result = get();
                    showResult(result.getMessage(), result.getStatus().isOk() ? OK_COLOR : ERROR_COLOR);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    log.error("Test Connection failed", e.getCause());
                    showResult(Bundle.getMessage("TestConnectionError", 0, String.valueOf(e.getCause())), ERROR_COLOR);
                } catch (java.util.concurrent.CancellationException e) {
                    showResult(" ", UIManager.getColor("Label.foreground"));
                }
            }
        };
        _testWorker.execute();
    }

    /**
     * @return the running or last Test Connection worker, for tests
     */
    SwingWorker<ConnectionCheck.Result, Void> getTestWorker() {
        return _testWorker;
    }

    private void showResult(String message, Color color) {
        testResultLabel.setForeground(color);
        testResultLabel.setText("<html>" + escape(message) + "</html>"); // NOI18N
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public String getPreferencesItem() {
        return PREFERENCES_ITEM;
    }

    @Override
    public String getPreferencesItemText() {
        return Bundle.getMessage("PreferencesItem");
    }

    @Override
    public String getTabbedPreferencesTitle() {
        return getPreferencesItemText();
    }

    @Override
    public String getLabelKey() {
        return null;
    }

    @Override
    public JComponent getPreferencesComponent() {
        return this;
    }

    @Override
    public boolean isPersistant() {
        return false;
    }

    @Override
    public String getPreferencesTooltip() {
        return null;
    }

    /**
     * Save the fields. An invalid URL is not saved; the previous one is kept.
     */
    @Override
    public void savePreferences() {
        if (!isDirty()) {
            return;
        }
        if (ConnectionCheck.validateUrl(urlText()) == null) {
            String url = urlText();
            ApiSettings.setApiUrl(url.endsWith("/") ? url : url + "/");
        }
        ApiSettings.setApiKey(keyText());
        SyncSettings.getDefault().setIntervalMinutes(intervalValue());
        SyncSettings.getDefault().setCommentSync(commentSyncCheckBox.isSelected());
        try {
            InstanceManager.getDefault(RailOpsXml.class).save();
        } catch (IOException e) {
            log.error("Error writing RailOps settings", e);
            JmriJOptionPane.showMessageDialog(this, Bundle.getMessage("SettingsSaveError"),
                    Bundle.getMessage("ErrorTitle"), JmriJOptionPane.ERROR_MESSAGE);
        }
        _apiUrlWarning.refresh();
        loadFields();
    }

    @Override
    public boolean isDirty() {
        String savedUrl = ApiSettings.getApiUrl();
        String url = urlText();
        boolean urlChanged = !(url.equals(savedUrl) || (url + "/").equals(savedUrl));
        return urlChanged
                || !keyText().equals(ApiSettings.getApiKey())
                || intervalValue() != SyncSettings.getDefault().getIntervalMinutes()
                || commentSyncCheckBox.isSelected() != SyncSettings.getDefault().isCommentSync();
    }

    @Override
    public boolean isRestartRequired() {
        return false;
    }

    @Override
    public boolean isPreferencesValid() {
        return ConnectionCheck.validateUrl(urlText()) == null;
    }

    private static final Logger log = LoggerFactory.getLogger(RailOpsPreferencesPanel.class);
}

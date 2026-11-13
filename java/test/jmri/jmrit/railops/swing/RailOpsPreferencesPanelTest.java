package jmri.jmrit.railops.swing;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import jmri.InstanceManager;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.config.RailOpsXml;
import jmri.jmrit.railops.config.SyncSettings;
import jmri.profile.NullProfile;
import jmri.swing.PreferencesPanelTestBase;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

public class RailOpsPreferencesPanelTest extends PreferencesPanelTestBase<RailOpsPreferencesPanel> {

    @TempDir
    File folder;

    @Test
    public void showsSavedSettings() {
        ApiSettings.setApiKey("saved-key");
        SyncSettings.getDefault().setIntervalMinutes(30);
        prefsPanel.loadFields();

        assertEquals("saved-key", new String(prefsPanel.apiKeyField.getPassword()));
        assertEquals(ApiSettings.DEFAULT_API_URL, prefsPanel.apiUrlField.getText());
        assertEquals(30, prefsPanel.intervalSpinner.getValue());
        assertFalse(prefsPanel.commentSyncCheckBox.isSelected());
        assertFalse(prefsPanel.isDirty());
    }

    @Test
    public void editsAreDirtyAndSave() throws IOException {
        prefsPanel.apiKeyField.setText("new-key");
        prefsPanel.intervalSpinner.setValue(60);
        prefsPanel.commentSyncCheckBox.setSelected(true);
        prefsPanel.apiUrlField.setText("http://localhost:5000");

        assertTrue(prefsPanel.isDirty());
        prefsPanel.savePreferences();

        assertFalse(prefsPanel.isDirty());
        assertEquals("new-key", ApiSettings.getApiKey());
        assertEquals("http://localhost:5000/", ApiSettings.getApiUrl());
        assertEquals(60, SyncSettings.getDefault().getIntervalMinutes());
        assertTrue(SyncSettings.getDefault().isCommentSync());
        File saved = new File(InstanceManager.getDefault(RailOpsXml.class).getFilePath());
        String xml = Files.readString(saved.toPath());
        assertTrue(xml.contains("new-key") && xml.contains("intervalMinutes=\"60\""), xml);
    }

    @Test
    public void trailingSlashIsNotAChange() {
        prefsPanel.apiUrlField.setText(ApiSettings.DEFAULT_API_URL.substring(0, ApiSettings.DEFAULT_API_URL.length() - 1));

        assertFalse(prefsPanel.isDirty());
    }

    @Test
    public void invalidUrlIsNotSaved() {
        prefsPanel.apiUrlField.setText("not a url");
        prefsPanel.apiKeyField.setText("k");

        assertFalse(prefsPanel.isPreferencesValid());
        prefsPanel.savePreferences();

        assertEquals(ApiSettings.DEFAULT_API_URL, ApiSettings.getApiUrl(), "old URL kept");
        assertEquals("k", ApiSettings.getApiKey(), "other fields still saved");
    }

    @Test
    public void testConnectionWithoutKey() throws Exception {
        prefsPanel.apiKeyField.setText("");
        jmri.util.ThreadingUtil.runOnGUI(prefsPanel::testConnection);

        assertEquals(ConnectionCheck.Status.MISSING_KEY, prefsPanel.getTestWorker().get().getStatus());
        JUnitUtil.waitFor(() -> prefsPanel.testConnectionButton.isEnabled(), "button re-enabled");
        // the label is set on the EDT after the button, so wait for it too
        JUnitUtil.waitFor(() -> prefsPanel.testResultLabel.getText().contains("API key"),
                "result shown: " + prefsPanel.testResultLabel.getText());
    }

    @BeforeEach
    @Override
    public void setUp() {
        JUnitUtil.setUp();
        File profileDir = new File(folder, "profile");
        assertTrue(profileDir.mkdirs());
        assertDoesNotThrow(() -> JUnitUtil.resetProfileManager(new NullProfile(profileDir)));
        prefsPanel = new RailOpsPreferencesPanel();
    }
}

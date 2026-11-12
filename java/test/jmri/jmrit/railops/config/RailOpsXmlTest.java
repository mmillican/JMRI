package jmri.jmrit.railops.config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import jmri.InstanceManager;
import jmri.profile.NullProfile;
import jmri.profile.Profile;
import jmri.util.FileUtil;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

public class RailOpsXmlTest {

    private static final String LEGACY_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<rail-ops>\n"
            + "  <auth apiUrl=\"https://staging.example.test/\" apiKey=\"legacy-key\" />\n"
            + "  <roster collectionId=\"42\" />\n"
            + "</rail-ops>\n";

    private File profileDir;
    private File userFilesDir;
    private Profile profile;

    @Test
    public void settingsFileIsInProfile() {
        RailOpsXml xml = new RailOpsXml();
        assertEquals(new File(profileDir, "railops" + File.separator + "railops.xml").getAbsolutePath(),
                new File(xml.getFilePath()).getAbsolutePath());
    }

    @Test
    public void copiesLegacySettingsIntoProfile() throws IOException {
        FileUtil.setUserFilesPath(profile, userFilesDir.getAbsolutePath() + File.separator);
        File legacy = new File(userFilesDir, "railops" + File.separator + "railops.xml");
        writeLegacy(legacy);

        InstanceManager.getDefault(RailOpsXml.class);

        assertEquals("https://staging.example.test/", ApiSettings.getApiUrl());
        assertEquals("legacy-key", ApiSettings.getApiKey());
        File current = new File(InstanceManager.getDefault(RailOpsXml.class).getFilePath());
        assertTrue(current.exists(), "settings written to the profile");
        assertTrue(legacy.exists(), "legacy file left in place");
        assertFalse(Files.readString(current.toPath()).contains("collectionId"), "collection is dropped");
    }

    @Test
    public void profileSettingsWinOverLegacy() throws IOException {
        FileUtil.setUserFilesPath(profile, userFilesDir.getAbsolutePath() + File.separator);
        writeLegacy(new File(userFilesDir, "railops" + File.separator + "railops.xml"));

        RailOpsXml xml = new RailOpsXml();
        ApiSettings.setApiKey("profile-key");
        xml.save();
        ApiSettings.setApiKey("");

        xml.initialize();

        assertEquals("profile-key", ApiSettings.getApiKey());
    }

    @Test
    public void saveAndReloadRoundTrips() throws IOException {
        RailOpsXml xml = new RailOpsXml();
        ApiSettings.setApiUrl("https://localhost:5001/");
        ApiSettings.setApiKey("round-trip");
        SyncSettings.getDefault().setIntervalMinutes(30);
        SyncSettings.getDefault().setCommentSync(true);
        xml.save();

        ApiSettings.setApiUrl(ApiSettings.DEFAULT_API_URL);
        ApiSettings.setApiKey("");
        SyncSettings.getDefault().setIntervalMinutes(SyncSettings.DEFAULT_INTERVAL_MINUTES);
        SyncSettings.getDefault().setCommentSync(false);
        xml.initialize();

        assertEquals("https://localhost:5001/", ApiSettings.getApiUrl());
        assertEquals("round-trip", ApiSettings.getApiKey());
        assertEquals(30, SyncSettings.getDefault().getIntervalMinutes());
        assertTrue(SyncSettings.getDefault().isCommentSync());
    }

    @Test
    public void legacyFileGetsDefaultSyncSettings() throws IOException {
        FileUtil.setUserFilesPath(profile, userFilesDir.getAbsolutePath() + File.separator);
        writeLegacy(new File(userFilesDir, "railops" + File.separator + "railops.xml"));

        InstanceManager.getDefault(RailOpsXml.class);

        assertEquals(SyncSettings.DEFAULT_INTERVAL_MINUTES, SyncSettings.getDefault().getIntervalMinutes());
        assertFalse(SyncSettings.getDefault().isCommentSync(), "comment sync is off by default");
    }

    @Test
    public void noFilesLeavesDefaults() {
        InstanceManager.getDefault(RailOpsXml.class);

        assertEquals(ApiSettings.DEFAULT_API_URL, ApiSettings.getApiUrl());
        assertEquals("", ApiSettings.getApiKey());
    }

    private static void writeLegacy(File legacy) throws IOException {
        Files.createDirectories(legacy.getParentFile().toPath());
        Files.write(legacy.toPath(), LEGACY_XML.getBytes(StandardCharsets.UTF_8));
    }

    @BeforeEach
    public void setUp(@TempDir File folder) throws IOException {
        JUnitUtil.setUp();
        profileDir = new File(folder, "profile");
        userFilesDir = new File(folder, "userfiles");
        assertTrue(profileDir.mkdirs());
        assertTrue(userFilesDir.mkdirs());
        profile = new NullProfile(profileDir);
        JUnitUtil.resetProfileManager(profile);
        // setUserFilesPath notifies any Roster left listening by earlier tests
        JUnitUtil.initRosterConfigManager();
    }

    @AfterEach
    public void tearDown() {
        JUnitUtil.tearDown();
    }
}

package jmri.jmrit.railops.config;

import jmri.InstanceManagerAutoDefault;
import jmri.InstanceManagerAutoInitialize;
import jmri.jmrit.XmlFile;
import jmri.util.FileUtil;
import org.jdom2.Document;
import org.jdom2.Element;
import org.jdom2.JDOMException;
import org.jdom2.ProcessingInstruction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;

/**
 * Reads and writes the add-on's settings file, {@code <profile>/railops/railops.xml}.
 * <p>
 * Versions before the sync rewrite stored the file under the user files path,
 * which a user can point outside the profile (and share between profiles). On
 * first load, if the profile has no settings file but the old location does,
 * the API URL and key are copied across. The old file is left in place.
 */
public class RailOpsXml extends XmlFile implements InstanceManagerAutoDefault, InstanceManagerAutoInitialize {
    static final String FILE_DIRECTORY = "railops"; // NOI18N
    static final String FILE_NAME = "railops.xml"; // NOI18N

    public RailOpsXml() {
    }

    @Override
    public void initialize() {
        try {
            File current = new File(getFilePath());
            if (!current.exists()) {
                migrateLegacyFile(current);
                return;
            }
            readFile(current.getPath());
        } catch (IOException | JDOMException e) {
            log.error("Error reading RailOps settings", e);
        }
    }

    private void migrateLegacyFile(File current) throws IOException, JDOMException {
        File legacy = new File(getLegacyFilePath());
        if (!legacy.exists() || legacy.getCanonicalPath().equals(current.getCanonicalPath())) {
            return;
        }
        log.info("Copying RailOps settings from {} to {}", legacy.getPath(), current.getPath());
        readFile(legacy.getPath());
        save();
    }

    public void save() throws IOException {
        String path = getFilePath();
        log.info("Saving RailOps settings to {}", path);
        writeFile(path);
    }

    public void writeFile(String name) throws IOException {
        log.debug("writeFile {}", name);
        File file = findFile(name);
        if (file == null) {
            file = new File(name);
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create " + parent.getPath());
        }

        Element root = new Element("rail-ops"); // NOI18N
        // TODO: do we need a dtd file for the definitions?
        Document doc = newDocument(root, dtdLocation + "railops.dtd");

        java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("type", "text/xsl");
        m.put("href", xsltLocation + "railops.xsl"); // NOI18N
        // TODO: Do we need an XSL file?

        ProcessingInstruction p = new ProcessingInstruction("xml-stylesheet", m);
        doc.addContent(0, p);

        root.addContent(ApiSettings.store());
        root.addContent(SyncSettings.getDefault().store());

        writeXML(file, doc);
    }

    public void readFile(String name) throws JDOMException, IOException {
        if (findFile(name) == null) {
            log.debug("{} file not found", name);
            return;
        }

        Element root = rootFromName(name);
        if (root == null) {
            log.debug("{} file cannot be read", name);
            return;
        }

        ApiSettings.load(root);
        SyncSettings.getDefault().load(root);
    }

    /**
     * @return the settings file in the active profile
     */
    public String getFilePath() {
        return getDirectory(FileUtil.getProfilePath()) + FILE_NAME;
    }

    /**
     * @return where versions before the sync rewrite kept the settings file
     */
    public String getLegacyFilePath() {
        return getDirectory(FileUtil.getUserFilesPath()) + FILE_NAME;
    }

    /**
     * @return the add-on's folder in the active profile, with a trailing separator
     */
    public static String getProfileDirectory() {
        return getDirectory(FileUtil.getProfilePath());
    }

    private static String getDirectory(String base) {
        if (!base.endsWith(File.separator)) {
            base = base + File.separator;
        }
        return base + FILE_DIRECTORY + File.separator;
    }

    private static final Logger log = LoggerFactory.getLogger(RailOpsXml.class);
}

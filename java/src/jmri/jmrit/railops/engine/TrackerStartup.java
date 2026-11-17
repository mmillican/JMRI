package jmri.jmrit.railops.engine;

import java.io.IOException;

import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.profile.Profile;
import jmri.spi.PreferencesManager;
import jmri.util.ThreadingUtil;
import jmri.util.prefs.AbstractPreferencesManager;
import jmri.util.prefs.InitializationException;

import org.openide.util.lookup.ServiceProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts the {@link ChangeTracker} when JMRI loads a profile that syncs with RailOps (an API key
 * is set and the first reconcile has run), so renumbers and deletes are seen before the Sync
 * window opens. It never starts a sync.
 * <p>
 * JMRI calls every {@link PreferencesManager} as the profile loads; the tracker itself starts on
 * the GUI thread once startup has finished, because watching cars and engines loads the
 * operations roster.
 */
@ServiceProvider(service = PreferencesManager.class)
public class TrackerStartup extends AbstractPreferencesManager {

    @Override
    public void initialize(Profile profile) throws InitializationException {
        if (isInitialized(profile)) {
            return;
        }
        setInitialized(profile, true);
        try {
            if (ApiSettings.getApiKey().isEmpty() || SyncStateStore.getDefault().getState().getCursor() == null) {
                return;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("RailOps Sync could not read its state; JMRI renumbers are tracked once the Sync window opens", e);
            return;
        }
        ThreadingUtil.runOnGUIEventually(ChangeTracker::getDefault);
    }

    @Override
    public void savePreferences(Profile profile) {
        // nothing to save: the settings live in railops.xml
    }

    private static final Logger log = LoggerFactory.getLogger(TrackerStartup.class);
}

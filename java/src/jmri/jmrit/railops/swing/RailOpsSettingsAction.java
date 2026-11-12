package jmri.jmrit.railops.swing;

import apps.gui3.tabbedpreferences.TabbedPreferencesAction;

import jmri.jmrit.railops.Bundle;

/**
 * Opens JMRI's preferences window at the RailOps Sync pane.
 */
public class RailOpsSettingsAction extends TabbedPreferencesAction {

    public RailOpsSettingsAction() {
        super(Bundle.getMessage("SettingsMenu"), RailOpsPreferencesPanel.PREFERENCES_ITEM);
    }
}

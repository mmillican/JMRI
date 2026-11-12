package jmri.jmrit.railops.api;

import javax.annotation.CheckForNull;

/**
 * The change-feed cursor is older than the server's prune floor (410 Gone).
 * Changes may have been missed, so the add-on must do a full reconcile.
 */
public class CursorExpiredException extends ApiException {

    public CursorExpiredException(String message, @CheckForNull ProblemDetails problem) {
        super(message, 410, problem, null);
    }
}

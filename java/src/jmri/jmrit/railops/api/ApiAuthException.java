package jmri.jmrit.railops.api;

import javax.annotation.CheckForNull;

/**
 * The API key was missing, revoked, or not allowed to call the endpoint (401 or 403).
 * Sync must stop until the user fixes the key.
 */
public class ApiAuthException extends ApiException {

    public ApiAuthException(String message, int status, @CheckForNull ProblemDetails problem) {
        super(message, status, problem, null);
    }
}

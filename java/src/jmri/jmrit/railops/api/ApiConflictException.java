package jmri.jmrit.railops.api;

import javax.annotation.CheckForNull;

/**
 * A 409, usually a unique-index race with another writer. The sync write
 * endpoints are safe to resend, and the client already retried once.
 */
public class ApiConflictException extends ApiException {

    public ApiConflictException(String message, @CheckForNull ProblemDetails problem) {
        super(message, 409, problem, null);
    }

    @Override
    public boolean isRetryable() {
        return true;
    }
}

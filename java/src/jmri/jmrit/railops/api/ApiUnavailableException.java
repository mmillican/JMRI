package jmri.jmrit.railops.api;

import javax.annotation.CheckForNull;

/**
 * The server could not be reached or could not serve the request right now:
 * connection failure, timeout, 429 or 5xx. Safe to retry with backoff.
 */
public class ApiUnavailableException extends ApiException {

    public ApiUnavailableException(String message, int status, @CheckForNull ProblemDetails problem,
            @CheckForNull Throwable cause) {
        super(message, status, problem, cause);
    }

    @Override
    public boolean isRetryable() {
        return true;
    }
}

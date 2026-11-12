package jmri.jmrit.railops.api;

import javax.annotation.CheckForNull;

/**
 * A failed RailOps API call. Subclasses say how the caller should react:
 * <ul>
 * <li>{@link ApiAuthException}: the key was rejected. Stop and tell the user; never retry.</li>
 * <li>{@link ApiUnavailableException}: network, timeout, 429 or 5xx. Retry with backoff.</li>
 * <li>{@link ApiConflictException}: 409 after the client's own retry. Retry the batch later.</li>
 * <li>{@link CursorExpiredException}: 410 from the change feed. Do a full reconcile.</li>
 * <li>This class itself: any other 4xx, or a response the add-on cannot read. Report it.</li>
 * </ul>
 */
public class ApiException extends Exception {

    private final int _status;
    private final transient ProblemDetails _problem;

    public ApiException(String message, int status, @CheckForNull ProblemDetails problem, @CheckForNull Throwable cause) {
        super(message, cause);
        _status = status;
        _problem = problem;
    }

    /**
     * @return the HTTP status, or 0 when no response was received
     */
    public int getStatus() {
        return _status;
    }

    /**
     * @return the parsed problem details, if the server sent any
     */
    @CheckForNull
    public ProblemDetails getProblem() {
        return _problem;
    }

    /**
     * @return true when the same request may succeed if sent again later
     */
    public boolean isRetryable() {
        return false;
    }
}

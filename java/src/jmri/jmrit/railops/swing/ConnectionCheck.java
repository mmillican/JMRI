package jmri.jmrit.railops.swing;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;

import javax.annotation.CheckForNull;
import javax.annotation.Nonnull;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiAuthException;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.ApiUnavailableException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.SyncModels;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Test Connection check: validates the URL and key, calls the handshake and turns
 * the outcome into a message for the user. Blocks, so call it off the EDT.
 */
public final class ConnectionCheck {

    /** The scope the handshake must enable for roster sync. */
    static final String ROSTER_SCOPE = "roster"; // NOI18N

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    public enum Status {
        OK,
        MISSING_KEY,
        INVALID_URL,
        INCOMPATIBLE,
        NO_ROSTER_SCOPE,
        KEY_REJECTED,
        UNREACHABLE,
        NOT_FOUND,
        ERROR;

        public boolean isOk() {
            return this == OK;
        }
    }

    public static final class Result {
        private final Status _status;
        private final String _message;

        Result(Status status, String message) {
            _status = status;
            _message = message;
        }

        public Status getStatus() {
            return _status;
        }

        /**
         * @return a sentence for the user
         */
        public String getMessage() {
            return _message;
        }
    }

    private ConnectionCheck() {
    }

    /**
     * @param url the API base URL as typed
     * @return a message saying what is wrong with the URL, or null when it is usable
     */
    @CheckForNull
    public static String validateUrl(@CheckForNull String url) {
        String trimmed = url == null ? "" : url.trim();
        if (trimmed.isEmpty()) {
            return Bundle.getMessage("SettingsUrlMissing");
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("https") || scheme.equals("http")) || uri.getHost() == null) { // NOI18N
                return Bundle.getMessage("SettingsUrlInvalid", trimmed);
            }
            if (uri.getQuery() != null || uri.getFragment() != null) {
                return Bundle.getMessage("SettingsUrlInvalid", trimmed);
            }
        } catch (URISyntaxException e) {
            return Bundle.getMessage("SettingsUrlInvalid", trimmed);
        }
        return null;
    }

    /**
     * Check a URL and key that may not have been saved yet.
     *
     * @param url    the API base URL
     * @param apiKey the API key
     * @return the outcome
     * @throws InterruptedException if the thread is interrupted while waiting for the server
     */
    @Nonnull
    public static Result check(@CheckForNull String url, @CheckForNull String apiKey) throws InterruptedException {
        String urlProblem = validateUrl(url);
        if (urlProblem != null) {
            return new Result(Status.INVALID_URL, urlProblem);
        }
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            return new Result(Status.MISSING_KEY, Bundle.getMessage("TestConnectionKeyMissing"));
        }
        String base = url.trim();
        RailOpsClient client = new RailOpsClient(base, key, RailOpsClient.DEFAULT_CONNECT_TIMEOUT, REQUEST_TIMEOUT);
        return check(client, base);
    }

    /**
     * @param client a client for the URL and key being checked
     * @param url    the URL, for messages
     * @return the outcome
     * @throws InterruptedException if the thread is interrupted while waiting for the server
     */
    @Nonnull
    static Result check(@Nonnull RailOpsClient client, @Nonnull String url) throws InterruptedException {
        SyncModels.Handshake h;
        try {
            h = client.handshake();
        } catch (ApiAuthException e) {
            log.info("Test Connection: key rejected ({})", e.getStatus());
            return new Result(Status.KEY_REJECTED, Bundle.getMessage("TestConnectionKeyRejected"));
        } catch (ApiUnavailableException e) {
            log.info("Test Connection: {}", e.getMessage());
            if (e.getStatus() == 0) {
                return new Result(Status.UNREACHABLE, Bundle.getMessage("TestConnectionUnreachable", url));
            }
            return new Result(Status.UNREACHABLE, Bundle.getMessage("TestConnectionServerDown", e.getStatus()));
        } catch (ApiException e) {
            log.info("Test Connection: {}", e.getMessage());
            int status = e.getStatus();
            if (status == 404 || (status >= 300 && status < 400)) {
                return new Result(Status.NOT_FOUND, Bundle.getMessage("TestConnectionNotFound", url, status));
            }
            String detail = e.getProblem() == null ? null : e.getProblem().describe();
            return new Result(Status.ERROR, Bundle.getMessage("TestConnectionError",
                    status, detail == null ? e.getMessage() : detail));
        }

        if (!h.compatible) {
            return new Result(Status.INCOMPATIBLE, Bundle.getMessage("TestConnectionIncompatible",
                    RailOpsClient.PROTOCOL_VERSION, h.minSupportedProtocolVersion, h.protocolVersion));
        }
        if (h.enabledScopes == null || !h.enabledScopes.contains(ROSTER_SCOPE)) {
            return new Result(Status.NO_ROSTER_SCOPE, Bundle.getMessage("TestConnectionNoRoster", account(h)));
        }
        return new Result(Status.OK, Bundle.getMessage("TestConnectionOk", account(h)));
    }

    private static String account(SyncModels.Handshake h) {
        return h.accountName == null || h.accountName.isEmpty()
                ? Bundle.getMessage("TestConnectionUnnamedAccount") : h.accountName;
    }

    private static final Logger log = LoggerFactory.getLogger(ConnectionCheck.class);
}

package org.btsn.handlers;

/** Reserved host-generated routing outcomes; not business-service return contracts.
 * Naming or classifying these values does not by itself enable routing or retries.
 */
public enum InfrastructureOutcome {
    BUFFER_FULL,
    SERVICE_UNAVAILABLE,
    SERVICE_TIMEOUT,
    INVOCATION_FAILED;

    /** Reserved return vocabulary, independent of who produced the value. */
    static InfrastructureOutcome fromReturnValue(String value) {
        if ("BUFFER_FULL".equals(value)) return BUFFER_FULL;
        if ("SERVICE_UNAVAILABLE".equals(value)) return SERVICE_UNAVAILABLE;
        if ("SERVICE_TIMEOUT".equals(value)) return SERVICE_TIMEOUT;
        if ("INVOCATION_FAILED".equals(value)) return INVOCATION_FAILED;
        return null;
    }

    /**
     * Conservative classification of typed causes from invocation adapters.
     * A response timeout or generic failure does NOT prove the remote operation
     * did not execute. Never make retry decisions here, or infer a cause from text.
     */
    static InfrastructureOutcome fromInvocationFailure(Throwable failure) {
        // The cause chain can be supplied by application code. Bound traversal.
        boolean timeout = false;
        for (int depth = 0; failure != null && depth < 32; depth++, failure = failure.getCause()) {
            if (failure instanceof java.net.ConnectException
                    || failure instanceof java.net.UnknownHostException
                    || failure instanceof java.net.NoRouteToHostException
                    || failure instanceof java.net.http.HttpConnectTimeoutException)
                return SERVICE_UNAVAILABLE;
            if (failure instanceof java.net.http.HttpTimeoutException
                    || failure instanceof java.net.SocketTimeoutException
                    || failure instanceof java.util.concurrent.TimeoutException) timeout = true;
        }
        return timeout ? SERVICE_TIMEOUT : INVOCATION_FAILED;
    }
}

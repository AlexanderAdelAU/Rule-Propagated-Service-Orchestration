package org.btsn.handlers;

/** Reserved host-generated routing outcomes; not business-service return contracts.
 * Naming these values does not by itself enable rerouting or automatic retries.
 */
public enum InfrastructureOutcome {
    BUFFER_FULL,
    SERVICE_UNAVAILABLE,
    SERVICE_TIMEOUT,
    INVOCATION_FAILED
}

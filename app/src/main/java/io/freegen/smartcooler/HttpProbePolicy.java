package io.freegen.smartcooler;

/**
 * Timeouts for Smart Cooler /data checks. Android's connection timeout and
 * response read timeout are deliberately independent: an unresponsive IP
 * should not keep the scan waiting, but a reachable, busy ESP32 still gets
 * time to finish its HTTP response.
 *
 * FAST candidates retain the previous retry policy. FALLBACK addresses have
 * already received a TCP/80 + ICMP check, so another two-try HTTP sequence
 * adds little value on a quiet LAN and delays completion of the entire scan.
 */
final class HttpProbePolicy {
    static final int FALLBACK_CONNECT_TIMEOUT_MS = 900;
    static final int FALLBACK_READ_TIMEOUT_MS = 1500;
    static final int FALLBACK_TIMEOUT_RETRIES = 0;

    private final int firstConnectMs;
    private final int firstReadMs;
    private final int timeoutRetries;

    private HttpProbePolicy(int firstConnectMs, int firstReadMs, int timeoutRetries) {
        this.firstConnectMs = firstConnectMs;
        this.firstReadMs = firstReadMs;
        this.timeoutRetries = timeoutRetries;
    }

    static HttpProbePolicy forRequest(String origin, int timeoutMs, boolean tracing) {
        if ("FALLBACK".equals(origin)) {
            return new HttpProbePolicy(FALLBACK_CONNECT_TIMEOUT_MS,
                    FALLBACK_READ_TIMEOUT_MS, FALLBACK_TIMEOUT_RETRIES);
        }
        return new HttpProbePolicy(timeoutMs, timeoutMs, tracing ? 1 : 0);
    }

    int connectTimeoutMs(int attempt) { return attempt == 0 ? firstConnectMs : 2000; }
    int readTimeoutMs(int attempt) { return attempt == 0 ? firstReadMs : 2000; }
    int maxAttempts() { return timeoutRetries + 1; }
    boolean retryOnTimeout(int attempt) { return attempt < timeoutRetries; }
}

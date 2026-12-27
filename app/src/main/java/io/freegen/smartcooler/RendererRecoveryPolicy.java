package io.freegen.smartcooler;

/**
 * Prevents repeated WebView renderer restarts from becoming an infinite crash loop.
 * Uses monotonic Android elapsedRealtime; the counter is scoped to one Activity.
 */
final class RendererRecoveryPolicy {
    static final int MAX_ATTEMPTS = 2;
    static final long WINDOW_MS = 60_000L;

    private final int maxAttempts;
    private final long windowMs;
    private long windowStart = -1L;
    private int attempts;

    RendererRecoveryPolicy() {
        this(MAX_ATTEMPTS, WINDOW_MS);
    }

    RendererRecoveryPolicy(int maxAttempts, long windowMs) {
        if (maxAttempts < 1 || windowMs < 1) {
            throw new IllegalArgumentException("Recovery limits must be positive");
        }
        this.maxAttempts = maxAttempts;
        this.windowMs = windowMs;
    }

    /** Reserves one automatic recreation attempt, or rejects a crash loop. */
    boolean allow(long elapsedMs) {
        if (windowStart < 0 || elapsedMs < windowStart
                || elapsedMs - windowStart >= windowMs) {
            windowStart = elapsedMs;
            attempts = 0;
        }
        if (attempts >= maxAttempts) return false;
        attempts++;
        return true;
    }
}

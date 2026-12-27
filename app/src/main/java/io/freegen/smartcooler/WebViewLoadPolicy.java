package io.freegen.smartcooler;

/**
 * Keeps repeated selected-device checks from repeatedly reloading the same WebView URL.
 * This state belongs to a single WebView and is accessed on the main thread, except for
 * the synchronized read in a connection-check worker.
 *
 * A failed load may retry after the normal 8-second check interval. A load that never
 * calls onPageFinished/onReceivedError may retry after 20 seconds; it cannot hang forever.
 * Explicit user selection, network changes and renderer recreation reset this state.
 */
final class WebViewLoadPolicy {
    static final long RETRY_AFTER_FAILURE_MS = 8_000L;
    static final long LOADING_TIMEOUT_MS = 20_000L;

    private String url;
    private State state = State.IDLE;
    private long attemptAt;

    private enum State { IDLE, LOADING, READY, FAILED, NOT_FOUND }

    synchronized boolean begin(String nextUrl, long elapsedMs) {
        if (nextUrl == null || nextUrl.isEmpty()) return false;
        if (!nextUrl.equals(url) || state == State.IDLE) {
            url = nextUrl;
            state = State.LOADING;
            attemptAt = elapsedMs;
            return true;
        }
        if (state == State.READY || state == State.NOT_FOUND) return false;
        long age = elapsedMs - attemptAt;
        if (age >= 0 && age < (state == State.LOADING
                ? LOADING_TIMEOUT_MS : RETRY_AFTER_FAILURE_MS)) return false;
        state = State.LOADING;
        attemptAt = elapsedMs;
        return true;
    }

    synchronized void ready() { if (state != State.IDLE) state = State.READY; }

    synchronized void failed() {
        if (state != State.IDLE && state != State.NOT_FOUND) state = State.FAILED;
    }

    /** HTTP 404 is terminal until the user reselects the UI or the network changes. */
    synchronized void notFound() { if (state != State.IDLE) state = State.NOT_FOUND; }

    synchronized boolean loadingTimedOut(long elapsedMs) {
        return state == State.LOADING && (elapsedMs < attemptAt
                || elapsedMs - attemptAt >= LOADING_TIMEOUT_MS);
    }

    synchronized void reset() {
        url = null;
        state = State.IDLE;
        attemptAt = 0L;
    }
}

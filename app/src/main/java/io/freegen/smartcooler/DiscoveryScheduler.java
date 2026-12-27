package io.freegen.smartcooler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Two-phase, cold subnet discovery. Stage one identifies reachable candidates and
 * validates them immediately. Stage two checks EVERY remaining address using the
 * authoritative HTTP /data endpoint, including hosts that ignored ICMP and TCP.
 * No saved-IP inventory, ARP cache, mDNS, root, or firmware changes are required.
 *
 * Network operations are supplied by the Android caller. This class is plain Java
 * so its ordering, cancellation, deduplication and fallback can be unit-tested.
 */
public final class DiscoveryScheduler {
    private DiscoveryScheduler() { }

    public interface StopSignal { boolean stopped(); }
    public interface FastCheck<T> { FastResult<T> check(String host) throws Exception; }
    public interface HttpCheck<T> { T check(String host) throws Exception; }

    public interface Listener<T> {
        void found(String host, T device, String phase);
        void progress(String phase, int completed, int total);
        void failure(String host, String phase, Exception error);
    }

    public static final class FastResult<T> {
        public final boolean candidate;
        public final T device;
        private FastResult(boolean candidate, T device) {
            this.candidate = candidate;
            this.device = device;
        }
        public static <T> FastResult<T> candidate(T device) {
            return new FastResult<>(true, device);
        }
        public static <T> FastResult<T> notCandidate() {
            return new FastResult<>(false, null);
        }
    }

    public static final class Result {
        public final int targets;
        public int fastCompleted;
        public int fastCandidates;
        public int fallbackCompleted;
        public int found;
        public boolean cancelled;
        private Result(int targets) { this.targets = targets; }
    }

    private static final class Step<T> {
        final String host;
        final boolean candidate;
        final T device;
        final Exception error;

        Step(String host, boolean candidate, T device, Exception error) {
            this.host = host;
            this.candidate = candidate;
            this.device = device;
            this.error = error;
        }
    }

    public static <T> Result run(Collection<String> allHosts, ExecutorService executor,
                                  StopSignal stop, FastCheck<T> fastCheck,
                                  HttpCheck<T> fallbackHttp, Listener<T> listener)
            throws InterruptedException {
        List<String> hosts = new ArrayList<>(new LinkedHashSet<>(allHosts));
        Result result = new Result(hosts.size());
        List<Future<Step<T>>> jobs = new ArrayList<>();
        try {
            CompletionService<Step<T>> fast = new ExecutorCompletionService<>(executor);
            for (String host : hosts) {
                if (stop.stopped()) { result.cancelled = true; break; }
                jobs.add(fast.submit(() -> {
                    if (stop.stopped()) return new Step<>(host, false, null, null);
                    try {
                        FastResult<T> r = fastCheck.check(host);
                        return new Step<>(host, r.candidate, r.device, null);
                    } catch (Exception e) {
                        return new Step<>(host, false, null, e);
                    }
                }));
            }

            List<String> unresolved = new ArrayList<>();
            int submitted = jobs.size();
            for (int i = 0; i < submitted; i++) {
                if (stop.stopped()) { result.cancelled = true; break; }
                Step<T> step = get(fast);
                result.fastCompleted++;
                if (step.error != null) listener.failure(step.host, "FAST", step.error);
                if (step.candidate) {
                    result.fastCandidates++;
                    if (step.device != null) {
                        result.found++;
                        listener.found(step.host, step.device, "FAST");
                    }
                } else {
                    unresolved.add(step.host);
                }
                listener.progress("FAST", result.fastCompleted, result.targets);
            }
            if (result.cancelled || stop.stopped()) {
                result.cancelled = true;
                return result;
            }

            // All negative, unsupported and failed fast checks receive a full HTTP
            // verification. A device is never ruled out by an unanswered ping.
            CompletionService<Step<T>> fallback = new ExecutorCompletionService<>(executor);
            for (String host : unresolved) {
                if (stop.stopped()) { result.cancelled = true; break; }
                jobs.add(fallback.submit(() -> {
                    if (stop.stopped()) return new Step<>(host, false, null, null);
                    try {
                        return new Step<>(host, false, fallbackHttp.check(host), null);
                    } catch (Exception e) {
                        return new Step<>(host, false, null, e);
                    }
                }));
            }
            int fallbackSubmitted = jobs.size() - submitted;
            for (int i = 0; i < fallbackSubmitted && !result.cancelled; i++) {
                if (stop.stopped()) { result.cancelled = true; break; }
                Step<T> step = get(fallback);
                result.fallbackCompleted++;
                if (step.error != null) listener.failure(step.host, "FALLBACK", step.error);
                if (step.device != null) {
                    result.found++;
                    listener.found(step.host, step.device, "FALLBACK");
                }
                listener.progress("FALLBACK", result.fallbackCompleted, fallbackSubmitted);
            }
            result.cancelled |= stop.stopped();
            return result;
        } finally {
            for (Future<Step<T>> job : jobs) job.cancel(true);
        }
    }

    private static <T> Step<T> get(CompletionService<Step<T>> completion)
            throws InterruptedException {
        try {
            return completion.take().get();
        } catch (ExecutionException e) {
            // Callable failures are returned inside Step; an ExecutionException
            // here indicates a scheduler bug rather than an individual dead host.
            throw new IllegalStateException("Discovery worker failed unexpectedly", e);
        }
    }
}

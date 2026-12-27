package io.freegen.smartcooler;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Thread-safe, size-bounded diagnostics for explicit Wi-Fi discovery.
 * Does not record HTTP response bodies, Authorization headers, or credentials.
 * Repeated transport errors are grouped so the underlying cause remains visible.
 */
public final class ScanTrace {
    private static final int MAX_DETAIL_CHARS = 17_000;
    private static final int MAX_NETWORK_CONTEXT_CHARS = 5_000;
    private static final int MAX_FAILURE_GROUPS = 20;
    private static final int MAX_CAUSE_CHARS = 240;
    private static final int MAX_FAST_DETAIL_CHARS = 4_000;
    private static final Pattern IPV4 = Pattern.compile("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])");
    private static final Pattern PORT = Pattern.compile("(?i)\\bport[ =:]+\\d+\\b");
    private static final Pattern COLON_PORT = Pattern.compile("(?<=<ip>):\\d{2,5}\\b");
    private static final Pattern ELAPSED = Pattern.compile("(?i)\\bafter\\s+\\d+\\s*ms\\b");
    private static final Pattern AUTH = Pattern.compile("(?i)\\b(?:proxy-)?authorization\\s*[:=]\\s*(?:basic|bearer)\\s+[^\\s;,]+");
    private static final Pattern COOKIE = Pattern.compile("(?i)\\b(?:set-)?cookie\\s*[:=]\\s*[^\\s;,]+");
    private static final Pattern SECRET = Pattern.compile("(?i)\\b(?:password|passwd|token|api[_-]?key)\\s*[:=]\\s*[^\\s;,]+");
    private static final Pattern URL_USERINFO = Pattern.compile("(?i)(https?://)[^\\s/@:]+:[^\\s/@]+@");

    private final long startedAt = System.currentTimeMillis();
    private final String ip;
    private final int prefix;
    private final String gateway;
    private final int targetCount;
    private final int scanCap;
    private final StringBuilder details = new StringBuilder();
    private final StringBuilder fastDetails = new StringBuilder();
    private final Map<String, Integer> fastSignals = new LinkedHashMap<>();
    private final Map<String, Integer> candidateSources = new LinkedHashMap<>();
    private final Map<String, FailureGroup> fastFailures = new LinkedHashMap<>();
    private final Map<String, FailureGroup> failures = new LinkedHashMap<>();
    private final Map<String, Integer> failedStages = new LinkedHashMap<>();
    private String networkContext = "Not captured";
    private String fastInterfaceContext = "Not determined";
    private int attempts;
    private int completedHosts;
    private int retries;
    private int found;
    private int foundFast;
    private int foundFallback;
    private long firstFoundAtMs = -1;
    private String firstFoundSource = "none";
    private int timeouts;
    private int refused;
    private int networkErrors;
    private int httpErrors;
    private int invalidJson;
    private int missingId;
    private int otherFailures;
    private int omitted;
    private int extraFailureGroups;
    private int fastNetworkErrors;
    private int fastAttempts;
    private int omittedFast;
    private int fastCandidates;
    private int fastCompleted;
    private int fallbackCompleted;
    private int fallbackTargets;
    private int extraFastFailureGroups;
    private long fastElapsedMs = -1;
    private long fallbackElapsedMs = -1;

    public ScanTrace(String ip, int prefix, String gateway, int targetCount, int scanCap) {
        this.ip = ip;
        this.prefix = prefix;
        this.gateway = gateway == null ? "unknown" : gateway;
        this.targetCount = targetCount;
        this.scanCap = scanCap;
    }

    /** Capture once before probing. Context is read-only Android network metadata. */
    public synchronized void setNetworkContext(String context) {
        if (context != null && !context.isEmpty()) {
            networkContext = limit(redact(context).replace('\r', ' ').replace('\t', ' '),
                    MAX_NETWORK_CONTEXT_CHARS);
        }
    }

    public synchronized void setFastInterfaceContext(String description) {
        fastInterfaceContext = limit(clean(description), 260);
    }

    /**
     * Record an individual /data attempt. terminal=false means a timeout will be retried;
     * completedHosts counts target IPs, not retry attempts.
     */
    public synchronized void note(String host, String outcome, long elapsedMs, String stage,
                                  int attemptNumber, boolean terminal, Throwable error) {
        note(host, outcome, elapsedMs, stage, attemptNumber, terminal, error, "DIRECT");
    }

    /** Record quick TCP/ICMP discovery evidence separately from HTTP /data attempts. */
    public synchronized void noteFast(String host, String protocol, String outcome,
                                      long elapsedMs, Throwable error) {
        fastAttempts++;
        String safeProtocol = clean(protocol);
        String safeOutcome = clean(outcome);
        String key = safeProtocol + " " + safeOutcome;
        fastSignals.put(key, fastSignals.getOrDefault(key, 0) + 1);
        if (error != null) {
            String causeText = describeError(error);
            String signature = key + "|" + normalizeCause(causeText);
            FailureGroup group = fastFailures.get(signature);
            if (group == null && fastFailures.size() < MAX_FAILURE_GROUPS) {
                group = new FailureGroup(key, "FAST_DISCOVERY", causeText);
                fastFailures.put(signature, group);
            }
            if (group == null) extraFastFailureGroups++;
            else group.add(host);
        }
        // Successful signals and errors are the most useful evidence; bound noise.
        if (error != null || "OPEN".equals(outcome) || "REACHABLE".equals(outcome)) {
            String line = host + " | " + key + " | " + elapsedMs + " ms"
                    + (error == null ? "" : " | " + error.getClass().getSimpleName()) + "\n";
            if (fastDetails.length() + line.length() <= MAX_FAST_DETAIL_CHARS) {
                fastDetails.append(line);
            } else omittedFast++;
        }
    }

    public synchronized void noteFastCandidate(String host, String signal) {
        fastCandidates++;
        String key = clean(signal);
        candidateSources.put(key, candidateSources.getOrDefault(key, 0) + 1);
    }

    /** Stage timings and host coverage, including partial/cancelled scans. */
    public synchronized void setDiscoveryPhases(long fastMs, long fallbackMs,
                                                int fastDone, int candidates,
                                                int fallbackDone) {
        fastElapsedMs = fastMs;
        fallbackElapsedMs = fallbackMs;
        fastCompleted = fastDone;
        fastCandidates = candidates;
        fallbackCompleted = fallbackDone;
        fallbackTargets = Math.max(0, targetCount - candidates);
    }

    public synchronized void note(String host, String outcome, long elapsedMs, String stage,
                                  int attemptNumber, boolean terminal, Throwable error,
                                  String origin) {
        String safeOrigin = clean(origin);
        attempts++;
        if (attemptNumber > 1) retries++;
        if (terminal) completedHosts++;
        if ("FOUND".equals(outcome)) {
            found++;
            if ("FAST".equals(safeOrigin)) foundFast++;
            if ("FALLBACK".equals(safeOrigin)) foundFallback++;
            if (firstFoundAtMs < 0) {
                firstFoundAtMs = System.currentTimeMillis() - startedAt;
                firstFoundSource = safeOrigin;
            }
        } else if ("TIMEOUT".equals(outcome)) timeouts++;
        else if ("CONNECTION_REFUSED".equals(outcome)) refused++;
        else if ("NETWORK_ERROR".equals(outcome)) {
            networkErrors++;
            if (elapsedMs <= 50) fastNetworkErrors++;
        } else if (outcome.startsWith("HTTP_")) httpErrors++;
        else if ("INVALID_JSON".equals(outcome)) invalidJson++;
        else if ("MISSING_DEVICE_ID".equals(outcome)) missingId++;
        else otherFailures++;

        String safeStage = clean(stage == null ? "UNKNOWN" : stage);
        String exceptionName = error == null ? "" : error.getClass().getSimpleName();
        if (!"FOUND".equals(outcome)) {
            failedStages.put(safeStage, failedStages.getOrDefault(safeStage, 0) + 1);
            String causeText = describeError(error);
            String fingerprint = safeOrigin + "|" + outcome + "|" + safeStage + "|"
                    + normalizeCause(causeText);
            FailureGroup group = failures.get(fingerprint);
            if (group == null && failures.size() < MAX_FAILURE_GROUPS) {
                group = new FailureGroup(outcome + " [" + safeOrigin + "]", safeStage, causeText);
                failures.put(fingerprint, group);
            }
            if (group == null) extraFailureGroups++;
            else group.add(host);
        }

        String line = host + " | " + attemptNumber
                + (terminal ? " (final)" : " (retry planned)") + " | " + safeStage
                + " | " + outcome + " | " + elapsedMs + " ms | Source: " + safeOrigin
                + (exceptionName.isEmpty() ? "" : " | " + exceptionName) + "\n";
        if (details.length() + line.length() <= MAX_DETAIL_CHARS) details.append(line);
        else omitted++;
    }

    public synchronized boolean shouldOfferReport() { return found == 0; }

    public synchronized int foundCount() { return found; }

    public synchronized String render(String endStatus) {
        String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
                .format(new Date(startedAt));
        StringBuilder out = new StringBuilder(32_768);
        out.append("Smart Cooler Wi-Fi discovery diagnostics\n")
                .append("Report format: 4\n")
                .append("Started: ").append(timestamp).append('\n')
                .append("Duration ms: ").append(System.currentTimeMillis() - startedAt).append('\n')
                .append("Result: ").append(limit(clean(endStatus), 700)).append('\n')
                .append("Local Wi-Fi IPv4: ").append(ip).append('/').append(prefix).append('\n')
                .append("Wi-Fi gateway: ").append(gateway).append('\n')
                .append("Probe targets: ").append(targetCount).append(" (max configured: ")
                .append(scanCap).append(")\n")
                .append("Coverage: ").append(prefix < 22 ? "SAMPLED large network" : "Complete subnet")
                .append(" (phone excluded; saved IPs included)\n")
                .append("Probe attempts: ").append(attempts).append('\n')
                .append("Hosts completed: ").append(completedHosts).append(" / ").append(targetCount).append('\n')
                .append("Retries: ").append(retries).append('\n')
                .append("Found: ").append(found).append('\n')
                .append("Found via fast stage: ").append(foundFast).append('\n')
                .append("Found via fallback: ").append(foundFallback).append('\n')
                .append("First device found after ms: ")
                .append(firstFoundAtMs < 0 ? "not found" : String.valueOf(firstFoundAtMs))
                .append(" (stage: ").append(firstFoundSource).append(")\n")
                .append("Timeout attempts: ").append(timeouts).append('\n')
                .append("Connection refused: ").append(refused).append('\n')
                .append("Network errors: ").append(networkErrors).append('\n')
                .append("Fast network errors (<=50ms): ").append(fastNetworkErrors).append('\n')
                .append("Unexpected HTTP statuses: ").append(httpErrors).append('\n')
                .append("Invalid JSON: ").append(invalidJson).append('\n')
                .append("Missing deviceId: ").append(missingId).append('\n')
                .append("Other failures: ").append(otherFailures).append('\n')
                .append("Omitted detail lines: ").append(omitted).append('\n')
                .append("Omitted fast detail lines: ").append(omittedFast).append("\n\n");

        out.append("Discovery algorithm: cold scan; TCP/80 + interface-bound ICMP, "
                + "immediate HTTP /data verification of candidates; HTTP /data fallback "
                + "for ALL non-candidates. Saved IPs do not reduce scan coverage.\n")
                .append("Fallback policy: one GET /data per remaining IP; ")
                .append("connect timeout ").append(HttpProbePolicy.FALLBACK_CONNECT_TIMEOUT_MS)
                .append(" ms; read timeout ").append(HttpProbePolicy.FALLBACK_READ_TIMEOUT_MS)
                .append(" ms; timeout retries ").append(HttpProbePolicy.FALLBACK_TIMEOUT_RETRIES)
                .append(". A timeout is inconclusive, not proof the host is absent.\n")
                .append("Fast ICMP network interface: ").append(fastInterfaceContext).append('\n')
                .append("Fast discovery time ms: ").append(fastElapsedMs).append('\n')
                .append("Fast targets completed: ").append(fastCompleted)
                .append(" / ").append(targetCount).append('\n')
                .append("Fast candidates: ").append(fastCandidates).append('\n')
                .append("Fast TCP/ICMP attempts: ").append(fastAttempts).append('\n')
                .append("Fallback HTTP time ms: ").append(fallbackElapsedMs).append('\n')
                .append("Fallback HTTP targets completed: ").append(fallbackCompleted)
                .append(" / ").append(fallbackTargets).append("\n\n");
        out.append("Fast discovery signal counts\n");
        if (fastSignals.isEmpty()) out.append("None\n");
        for (Map.Entry<String, Integer> entry : fastSignals.entrySet()) {
            out.append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
        }
        out.append("Fast candidate sources\n");
        if (candidateSources.isEmpty()) out.append("None\n");
        for (Map.Entry<String, Integer> entry : candidateSources.entrySet()) {
            out.append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
        }
        out.append("\nFast discovery exception signatures\n");
        if (fastFailures.isEmpty()) out.append("None\n");
        List<FailureGroup> fastGroups = new ArrayList<>(fastFailures.values());
        fastGroups.sort(Comparator.comparingInt((FailureGroup group) -> group.count).reversed());
        for (FailureGroup group : fastGroups) {
            out.append("Count: ").append(group.count).append(" | Signal: ")
                    .append(group.outcome).append('\n')
                    .append("  Cause: ").append(group.cause).append('\n')
                    .append("  Example hosts: ").append(group.exampleHosts).append('\n');
        }
        if (extraFastFailureGroups > 0) out.append("Fast exception signatures omitted: ")
                .append(extraFastFailureGroups).append('\n');
        out.append("\nFast discovery samples (bounded)\n")
                .append("Host | Transport / outcome | Time | Exception type\n")
                .append(fastDetails).append('\n');

        if (found == 0 && attempts > 0 && networkErrors == attempts) {
            out.append("Interpretation: No device found is inconclusive: every attempt failed "
                    + "with a network error before a valid HTTP response. Inspect the grouped "
                    + "exceptions and the Android network context below.\n\n");
        }
        if (completedHosts < targetCount) {
            out.append("Interpretation: Scan is incomplete; not all targets returned a final result.\n\n");
        }

        out.append("Probe stages: OPEN_CONNECTION = create connection; CONFIGURE_REQUEST = "
                + "configure GET; HTTP_STATUS = TCP connect and HTTP response status; "
                + "READ_BODY = receive response; PARSE_JSON = decode data; "
                + "CHECK_DEVICE_ID = validate Smart Cooler identity.\n\n");
        out.append("Failure stages (attempt counts)\n");
        if (failedStages.isEmpty()) out.append("None\n");
        for (Map.Entry<String, Integer> entry : failedStages.entrySet()) {
            out.append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
        }

        out.append("\nFailure signatures (grouped by outcome, stage and normalized exception)\n");
        if (failures.isEmpty()) out.append("None\n");
        List<FailureGroup> groups = new ArrayList<>(failures.values());
        groups.sort(Comparator.comparingInt((FailureGroup group) -> group.count).reversed());
        for (FailureGroup group : groups) {
            out.append("Count: ").append(group.count).append(" | Outcome: ")
                    .append(group.outcome).append(" | Stage: ").append(group.stage).append('\n')
                    .append("  Cause: ").append(group.cause).append('\n')
                    .append("  Example hosts: ").append(group.exampleHosts).append('\n');
        }
        if (extraFailureGroups > 0) {
            out.append("Additional ungrouped failure attempts: ")
                    .append(extraFailureGroups).append(" (signature limit reached)\n");
        }

        out.append("\nAndroid network context\n")
                .append(networkContext).append('\n')
                .append("\nPer-host attempts (bounded)\n")
                .append("Host | Attempt | Stage | Outcome | Time | Source | Exception type\n")
                .append(details);
        return out.toString();
    }

    private static String describeError(Throwable error) {
        if (error == null) return "(HTTP response or content validation; no exception)";
        StringBuilder result = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < 3; depth++) {
            if (depth > 0) result.append(" <- ");
            result.append(current.getClass().getSimpleName());
            if (current.getMessage() != null && !current.getMessage().isEmpty()) {
                result.append(": ").append(clean(current.getMessage()));
            }
            Throwable next = current.getCause();
            if (next == current) break;
            current = next;
        }
        return limit(result.toString(), MAX_CAUSE_CHARS);
    }

    private static String normalizeCause(String cause) {
        String normalized = IPV4.matcher(cause).replaceAll("<ip>");
        normalized = PORT.matcher(normalized).replaceAll("port <n>");
        normalized = COLON_PORT.matcher(normalized).replaceAll(":<port>");
        normalized = ELAPSED.matcher(normalized).replaceAll("after <ms>");
        return normalized;
    }

    /** Single-line, bounded diagnostic text with common secret-bearing fragments removed. */
    private static String clean(String text) {
        return redact(text).replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }

    private static String redact(String text) {
        if (text == null) return "unknown";
        String result = URL_USERINFO.matcher(text).replaceAll("$1[redacted]@");
        result = AUTH.matcher(result).replaceAll("Authorization: [redacted]");
        result = COOKIE.matcher(result).replaceAll("Cookie: [redacted]");
        return SECRET.matcher(result).replaceAll("secret=[redacted]");
    }

    private static String limit(String text, int cap) {
        return text.length() <= cap ? text : text.substring(0, cap) + " ...[truncated]";
    }

    private static final class FailureGroup {
        final String outcome;
        final String stage;
        final String cause;
        final StringBuilder exampleHosts = new StringBuilder();
        int count;

        FailureGroup(String outcome, String stage, String cause) {
            this.outcome = outcome;
            this.stage = stage;
            this.cause = cause;
        }

        void add(String host) {
            count++;
            if (count <= 3) {
                if (exampleHosts.length() > 0) exampleHosts.append(", ");
                exampleHosts.append(host);
            }
        }
    }
}

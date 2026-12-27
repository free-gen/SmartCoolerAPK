package io.freegen.smartcooler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Builds bounded IPv4 probe targets from the ACTUAL Wi-Fi prefix, not an assumed /24. */
public final class SubnetHosts {
    private SubnetHosts() { }

    /** Kept for compatibility with older standalone tests and callers. */
    public static List<String> fromLocalIpv4(String localIp) {
        return fromAddressAndPrefix(localIp, 24, null, 254);
    }

    /**
     * For /22 and smaller networks all hosts are examined. Larger networks are
     * sampled around the phone and gateway, with an explicit maxHosts cap.
     * This method never attempts to scan arbitrary RFC1918 ranges unrelated to Wi-Fi.
     */
    public static List<String> fromAddressAndPrefix(String localIp, int prefix,
                                                    String gateway, int maxHosts) {
        Long local = parse(localIp);
        if (local == null || prefix < 0 || prefix > 32 || maxHosts < 1) {
            return Collections.emptyList();
        }
        long mask = prefix == 0 ? 0L : (0xffffffffL << (32 - prefix)) & 0xffffffffL;
        long start = local & mask;
        long end = start | (~mask & 0xffffffffL);
        long min = prefix <= 30 ? start + 1 : start;
        long max = prefix <= 30 ? end - 1 : end;
        Set<Long> result = new LinkedHashSet<>();

        if (max >= min && max - min + 1 <= maxHosts + 1L) {
            for (long n = min; n <= max && result.size() < maxHosts; n++) {
                if (n != local) result.add(n);
            }
        } else if (max >= min) {
            // Large LANs can have tens of thousands of hosts: bound scan time.
            long localBlock = local & ~255L;
            addBlock(result, localBlock, min, max, local, maxHosts);
            Long gw = parse(gateway);
            if (gw != null && gw >= min && gw <= max) {
                addBlock(result, gw & ~255L, min, max, local, maxHosts);
            }
            for (int delta = 1; result.size() < maxHosts && delta <= 256; delta++) {
                addBlock(result, localBlock + (long) delta * 256, min, max, local, maxHosts);
                if (result.size() >= maxHosts) break;
                addBlock(result, localBlock - (long) delta * 256, min, max, local, maxHosts);
                if ((localBlock + (long) delta * 256 > max)
                        && (localBlock - (long) delta * 256 + 255 < min)) break;
            }
        }
        List<String> hosts = new ArrayList<>(result.size());
        for (Long numeric : result) hosts.add(toIpv4(numeric));
        return hosts;
    }

    private static void addBlock(Set<Long> result, long block, long min,
                                 long max, long local, int limit) {
        long first = Math.max(min, block);
        long last = Math.min(max, block + 255);
        for (long n = first; n <= last && result.size() < limit; n++) {
            if (n != local) result.add(n);
        }
    }

    private static Long parse(String ip) {
        if (ip == null) return null;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return null;
        long result = 0;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return null;
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) < '0' || part.charAt(i) > '9') return null;
            }
            int value;
            try { value = Integer.parseInt(part); }
            catch (NumberFormatException ignored) { return null; }
            if (value > 255) return null;
            result = (result << 8) | value;
        }
        return result;
    }

    private static String toIpv4(long ip) {
        return ((ip >>> 24) & 255) + "." + ((ip >>> 16) & 255) + "."
                + ((ip >>> 8) & 255) + "." + (ip & 255);
    }
}

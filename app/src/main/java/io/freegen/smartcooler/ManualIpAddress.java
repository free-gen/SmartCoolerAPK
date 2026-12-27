package io.freegen.smartcooler;

/**
 * Validates a manually entered IPv4 address without DNS lookups or Android APIs.
 * The WebView and HTTP API currently use port 80, so do not accept URLs or ports.
 */
public final class ManualIpAddress {
    private ManualIpAddress() { }

    /** Returns a canonical IPv4 address, or null when the input is invalid. */
    public static String normalize(String typed) {
        if (typed == null) return null;
        String value = typed.trim();
        String[] octets = value.split("\\.", -1);
        if (octets.length != 4) return null;

        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < octets.length; i++) {
            String part = octets[i];
            if (part.length() < 1 || part.length() > 3) return null;
            if (part.length() > 1 && part.charAt(0) == '0') return null;
            int number = 0;
            for (int j = 0; j < part.length(); j++) {
                char digit = part.charAt(j);
                if (digit < '0' || digit > '9') return null;
                number = number * 10 + (digit - '0');
            }
            if (number > 255) return null;
            if (i > 0) normalized.append('.');
            normalized.append(number);
        }
        return normalized.toString();
    }
}

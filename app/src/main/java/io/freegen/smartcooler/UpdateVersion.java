package io.freegen.smartcooler;

/** Strict three-component release tags, e.g. v0.1.7. No prereleases or arbitrary URLs. */
final class UpdateVersion {
    private UpdateVersion() {}

    static boolean isNewer(String tag, String installed) {
        int[] incoming = parse(tag);
        int[] current = parse(installed);
        if (incoming == null || current == null) return false;
        for (int i = 0; i < 3; i++) {
            if (incoming[i] != current[i]) return incoming[i] > current[i];
        }
        return false;
    }

    private static int[] parse(String tag) {
        if (tag == null) return null;
        if (tag.startsWith("v")) tag = tag.substring(1);
        if (!tag.matches("[0-9]{1,7}\\.[0-9]{1,7}\\.[0-9]{1,7}")) return null;
        String[] parts = tag.split("\\.");
        try {
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2])};
        } catch (NumberFormatException error) { return null; }
    }
}

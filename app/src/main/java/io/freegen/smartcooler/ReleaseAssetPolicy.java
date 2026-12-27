package io.freegen.smartcooler;

import java.util.Locale;

/** Trust only a versioned APK asset from this project's official GitHub Releases. */
final class ReleaseAssetPolicy {
    static final long MAX_APK_BYTES = 50L * 1024L * 1024L;
    private static final String REPOSITORY =
            "https://github.com/free-gen/SmartCoolerAPK/releases/download/";

    private ReleaseAssetPolicy() { }

    static boolean isTrusted(String tag, String name, String url, String digest, long size) {
        return tag != null && tag.matches("v[0-9]{1,7}\\.[0-9]{1,7}\\.[0-9]{1,7}")
                && "SmartCooler.apk".equals(name)
                && (REPOSITORY + tag + "/SmartCooler.apk").equals(url)
                && size > 0 && size <= MAX_APK_BYTES
                && digest != null && digest.matches("(?i)sha256:[0-9a-f]{64}");
    }

    static boolean isExpectedDigest(String expected, String actualHex) {
        return expected != null && actualHex != null
                && expected.matches("(?i)sha256:[0-9a-f]{64}")
                && actualHex.matches("(?i)[0-9a-f]{64}")
                && expected.substring("sha256:".length()).equalsIgnoreCase(actualHex);
    }

    static String digestHex(byte[] digest) {
        StringBuilder value = new StringBuilder(digest.length * 2);
        for (byte item : digest) {
            value.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        }
        return value.toString();
    }
}

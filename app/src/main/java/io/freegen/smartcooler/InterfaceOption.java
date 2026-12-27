package io.freegen.smartcooler;

/** An interface served by ESP32 itself, not embedded in the APK. */
public enum InterfaceOption {
    ROOT("/", "Main Ui (/)") ,
    V2("/v2", "Main Ui v2 (/v2)"),
    V3("/v3", "Web App (/v3)");

    public final String path;
    public final String title;

    InterfaceOption(String path, String title) {
        this.path = path;
        this.title = title;
    }

    public String url(String ip) { return "http://" + ip + path; }

    public static InterfaceOption fromPath(String value) {
        for (InterfaceOption option : values()) {
            if (option.path.equals(value)) return option;
        }
        return V3;
    }
}

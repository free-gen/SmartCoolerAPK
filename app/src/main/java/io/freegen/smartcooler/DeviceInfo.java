package io.freegen.smartcooler;

/** One verified Smart Cooler returned by GET /data. */
public final class DeviceInfo {
    public final String ip;
    public final String id;

    public DeviceInfo(String ip, String id) {
        this.ip = ip;
        this.id = id;
    }
}

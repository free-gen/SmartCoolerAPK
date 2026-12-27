package io.freegen.smartcooler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stores every discovered IP, rather than stopping at the first responsive ESP32. */
public final class DeviceCatalog {
    private final Map<String, DeviceInfo> byIp = new HashMap<>();

    public boolean put(String ip, String id) {
        if (ip == null || id == null || ip.trim().isEmpty() || id.trim().isEmpty()) {
            return false;
        }
        DeviceInfo previous = byIp.put(ip.trim(), new DeviceInfo(ip.trim(), id.trim()));
        return previous == null || !previous.id.equals(id.trim());
    }

    public DeviceInfo findById(String id) {
        if (id == null) return null;
        for (DeviceInfo info : snapshot()) {
            if (id.equals(info.id)) return info;
        }
        return null;
    }

    public int size() { return byIp.size(); }

    public boolean isEmpty() { return byIp.isEmpty(); }

    public List<DeviceInfo> snapshot() {
        List<DeviceInfo> list = new ArrayList<>(byIp.values());
        list.sort(Comparator.comparing((DeviceInfo info) -> info.id)
                .thenComparing(info -> info.ip));
        return list;
    }
}

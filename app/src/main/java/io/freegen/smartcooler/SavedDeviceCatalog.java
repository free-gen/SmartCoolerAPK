package io.freegen.smartcooler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stable device inventory keyed by ESP32 deviceId, not a changing DHCP address. */
public final class SavedDeviceCatalog {
    public static final class Entry {
        public final String id;
        public final String ip;
        public final String name;
        public final String interfacePath;
        /** Reachability verified in THIS app session; never persisted. */
        public final boolean online;

        private Entry(String id, String ip, String name, String interfacePath, boolean online) {
            this.id = id;
            this.ip = ip;
            this.name = name;
            this.interfacePath = interfacePath;
            this.online = online;
        }

        public String displayName() {
            if (!name.isEmpty()) return name;
            // The default label matches the device's local hostname convention.
            // User-defined nicknames above take precedence.
            return "Smart Cooler · "
                    + id.substring(0, Math.min(4, id.length()))
                            .toLowerCase(java.util.Locale.ROOT);
        }
    }

    private final Map<String, Entry> byId = new LinkedHashMap<>();

    public synchronized boolean upsert(String id, String ip, boolean verified) {
        if (id == null || id.trim().isEmpty() || ManualIpAddress.normalize(ip) == null) return false;
        id = id.trim();
        ip = ManualIpAddress.normalize(ip);
        Entry old = byId.get(id);
        if (old != null && old.ip.equals(ip) && (!verified || old.online)) return false;
        byId.put(id, new Entry(id, ip, old == null ? "" : old.name,
                old == null ? "/v3" : old.interfacePath, verified || (old != null && old.online)));
        return true;
    }

    public synchronized boolean rename(String id, String name) {
        Entry old = byId.get(id);
        if (old == null) return false;
        String clean = name == null ? "" : name.trim();
        if (clean.equals(old.name)) return false;
        byId.put(id, new Entry(id, old.ip, clean, old.interfacePath, old.online));
        return true;
    }

    public synchronized boolean setInterface(String id, String path) {
        Entry old = byId.get(id);
        if (old == null || (!"/".equals(path) && !"/v2".equals(path) && !"/v3".equals(path))) return false;
        if (old.interfacePath.equals(path)) return false;
        byId.put(id, new Entry(id, old.ip, old.name, path, old.online));
        return true;
    }

    public synchronized boolean remove(String id) { return byId.remove(id) != null; }
    public synchronized int size() { return byId.size(); }
    public synchronized Entry find(String id) { return byId.get(id); }

    public synchronized Set<String> knownIps() {
        Set<String> result = new LinkedHashSet<>();
        for (Entry entry : byId.values()) result.add(entry.ip);
        return result;
    }

    public synchronized List<Entry> snapshot() {
        List<Entry> result = new ArrayList<>(byId.values());
        result.sort(Comparator.comparing(entry -> entry.displayName().toLowerCase(java.util.Locale.ROOT)));
        return result;
    }
}

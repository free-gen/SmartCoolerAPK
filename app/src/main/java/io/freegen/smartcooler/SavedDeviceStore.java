package io.freegen.smartcooler;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/** Local JSON persistence for the inventory; session reachability is deliberately omitted. */
public final class SavedDeviceStore {
    private static final String KEY = "saved_devices_v1";
    private SavedDeviceStore() { }

    public static SavedDeviceCatalog load(SharedPreferences preferences) {
        SavedDeviceCatalog catalog = new SavedDeviceCatalog();
        try {
            JSONArray array = new JSONArray(preferences.getString(KEY, "[]"));
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.optJSONObject(index);
                if (item == null) continue;
                String id = item.optString("id", "");
                if (!catalog.upsert(id, item.optString("ip", ""), false)) continue;
                catalog.rename(id.trim(), item.optString("name", ""));
                catalog.setInterface(id.trim(), item.optString("interface", "/v3"));
            }
        } catch (Exception invalid) {
            CrashReporter.recordIssue("DeviceInventoryReadFailure", "Cannot read saved Smart Cooler inventory", invalid);
        }
        return catalog;
    }

    public static void save(SharedPreferences preferences, SavedDeviceCatalog catalog) {
        JSONArray array = new JSONArray();
        try {
            for (SavedDeviceCatalog.Entry entry : catalog.snapshot()) {
                JSONObject item = new JSONObject();
                item.put("id", entry.id);
                item.put("ip", entry.ip);
                item.put("name", entry.name);
                item.put("interface", entry.interfacePath);
                array.put(item);
            }
            preferences.edit().putString(KEY, array.toString()).apply();
        } catch (Exception failure) {
            CrashReporter.recordIssue("DeviceInventorySaveFailure", "Cannot save Smart Cooler inventory", failure);
        }
    }
}

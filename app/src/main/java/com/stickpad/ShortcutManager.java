package com.stickpad;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

public class ShortcutManager {

    private static final String PREFS_NAME = "stickpad_shortcuts";
    private static final String KEY_LIST = "shortcuts_json";

    public static class Shortcut {
        public String label;
        public String value;
        public int uses;

        public Shortcut(String label, String value, int uses) {
            this.label = label;
            this.value = value;
            this.uses = uses;
        }
    }

    public static List<Shortcut> loadAll(Context ctx) {
        List<Shortcut> list = new ArrayList<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_LIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new Shortcut(
                    o.optString("label", ""),
                    o.optString("value", ""),
                    o.optInt("uses", 0)
                ));
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void saveAll(Context ctx, List<Shortcut> list) {
        JSONArray arr = new JSONArray();
        try {
            for (Shortcut s : list) {
                JSONObject o = new JSONObject();
                o.put("label", s.label);
                o.put("value", s.value);
                o.put("uses", s.uses);
                arr.put(o);
            }
        } catch (Exception ignored) {}
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
           .edit()
           .putString(KEY_LIST, arr.toString())
           .apply();
    }

    public static void add(Context ctx, String label, String value) {
        List<Shortcut> list = loadAll(ctx);
        list.add(new Shortcut(label.trim(), value, 0));
        saveAll(ctx, list);
    }

    public static void remove(Context ctx, int index) {
        List<Shortcut> list = loadAll(ctx);
        if (index >= 0 && index < list.size()) {
            list.remove(index);
            saveAll(ctx, list);
        }
    }
}

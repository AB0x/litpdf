package com.litpdf.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Recent files and the page each was left on. */
final class Store {
    static final class Item { String id, name; long size, time; int page; }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("litpdf", 0); }

    static List<Item> recent(Context c) {
        List<Item> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i); Item t = new Item();
                t.id = o.getString("id"); t.name = o.getString("name"); t.size = o.optLong("size"); t.time = o.optLong("time"); t.page = o.optInt("page");
                l.add(t);
            }
        } catch (JSONException ignored) { }
        return l;
    }
    private static void put(Context c, List<Item> l) {
        JSONArray a = new JSONArray();
        try {
            for (Item t : l) { if (a.length() >= 40) break; a.put(new JSONObject().put("id", t.id).put("name", t.name).put("size", t.size).put("time", t.time).put("page", t.page)); }
        } catch (JSONException ignored) { }
        prefs(c).edit().putString("recent", a.toString()).apply();
    }
    static int page(Context c, String id) { for (Item t : recent(c)) if (t.id.equals(id)) return t.page; return 0; }
    static void opened(Context c, String id, String name, long size, int page) {
        List<Item> l = recent(c); l.removeIf(t -> t.id.equals(id));
        Item t = new Item(); t.id = id; t.name = name; t.size = size; t.time = System.currentTimeMillis(); t.page = page;
        l.add(0, t); put(c, l);
    }
    /** Follows a rename or move; a null newId forgets the file. */
    static void moved(Context c, String id, String newId, String name) {
        List<Item> l = recent(c);
        if (newId == null) l.removeIf(t -> t.id.equals(id));
        else for (Item t : l) if (t.id.equals(id)) { t.id = newId; t.name = name; }
        put(c, l);
    }
}

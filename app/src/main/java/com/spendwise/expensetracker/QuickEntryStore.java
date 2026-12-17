package com.spendwise.expensetracker;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Lightweight, thread-safe queue and preference bridge between
 * QuickEntryActivity (zero-WebView popup sheet) and MainActivity (WebView).
 */
public final class QuickEntryStore {
    private static final String PREFS_NAME = "spendzwise_quick_store";
    private static final String KEY_PENDING = "pending_entries";
    private static final String KEY_PREFS = "quick_prefs";
    private static final int MAX_PENDING = 200;
    private static final Object LOCK = new Object();

    private QuickEntryStore() {}

    public static boolean enqueueEntry(Context ctx, JSONObject entry) {
        if (ctx == null || entry == null) return false;
        synchronized (LOCK) {
            try {
                SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = readArrayLocked(sp);
                if (arr.length() >= MAX_PENDING) {
                    JSONArray trimmed = new JSONArray();
                    int start = arr.length() - MAX_PENDING + 1;
                    for (int i = start; i < arr.length(); i++) {
                        trimmed.put(arr.opt(i));
                    }
                    arr = trimmed;
                }
                arr.put(entry);
                return sp.edit().putString(KEY_PENDING, arr.toString()).commit();
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static String getPendingJson(Context ctx) {
        if (ctx == null) return null;
        synchronized (LOCK) {
            try {
                SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = readArrayLocked(sp);
                return arr.length() > 0 ? arr.toString() : null;
            } catch (Exception e) {
                return null;
            }
        }
    }

    public static void ackPendingIds(Context ctx, JSONArray ids) {
        if (ctx == null || ids == null || ids.length() == 0) return;
        synchronized (LOCK) {
            try {
                Set<String> ackSet = new HashSet<>();
                for (int i = 0; i < ids.length(); i++) {
                    String id = ids.optString(i, "");
                    if (!id.isEmpty()) ackSet.add(id);
                }
                if (ackSet.isEmpty()) return;
                SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = readArrayLocked(sp);
                if (arr.length() == 0) return;
                JSONArray remaining = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) continue;
                    String id = obj.optString("id", "");
                    if (!ackSet.contains(id)) {
                        remaining.put(obj);
                    }
                }
                sp.edit().putString(KEY_PENDING, remaining.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    public static void savePrefs(Context ctx, String prefsJson) {
        if (ctx == null || prefsJson == null || prefsJson.isEmpty()) return;
        synchronized (LOCK) {
            try {
                new JSONObject(prefsJson);
                SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                sp.edit().putString(KEY_PREFS, prefsJson).apply();
            } catch (Exception ignored) {}
        }
    }

    public static JSONObject loadPrefs(Context ctx) {
        if (ctx == null) return new JSONObject();
        synchronized (LOCK) {
            try {
                SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String raw = sp.getString(KEY_PREFS, "");
                if (raw != null && !raw.isEmpty()) {
                    return new JSONObject(raw);
                }
            } catch (Exception ignored) {}
            return new JSONObject();
        }
    }

    private static JSONArray readArrayLocked(SharedPreferences sp) {
        try {
            String raw = sp.getString(KEY_PENDING, "[]");
            if (raw != null && !raw.isEmpty()) {
                return new JSONArray(raw);
            }
        } catch (Exception ignored) {}
        return new JSONArray();
    }
}

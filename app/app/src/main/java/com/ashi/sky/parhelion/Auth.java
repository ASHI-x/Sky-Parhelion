package com.ashi.sky.parhelion;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.HttpURLConnection;

/** 两端共用的可选自定义验证密钥。留空时保持旧版无密钥行为。 */
final class Auth {
    static final String PREFS = "ph";
    static final String PREF_KEY = "auth_key";
    static final String HEADER = "X-Parhelion-Key";

    private Auth() { }

    static String getKey(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String k = sp.getString(PREF_KEY, "");
        return k == null ? "" : k.trim();
    }

    static void addAuth(HttpURLConnection c, Context ctx) {
        String k = getKey(ctx);
        if (!k.isEmpty()) c.setRequestProperty(HEADER, android.net.Uri.encode(k));
    }
}

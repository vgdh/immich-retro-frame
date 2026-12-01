package com.vitaly.immichframe;

import android.content.Context;
import android.content.SharedPreferences;

/** Settings storage. One SharedPreferences file, all keys are strings/ints/bools. */
public final class Cfg {
    public static final String FILE = "immichframe";

    public static final String SERVER = "server";
    public static final String KEY = "key";
    public static final String ALBUM_ID = "albumId";
    public static final String ALBUM_NAME = "albumName";
    public static final String INTERVAL = "interval";
    public static final String FILL = "fill";
    public static final String BOOT = "boot";

    private Cfg() {
    }

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String str(Context c, String k, String def) {
        String v = sp(c).getString(k, def);
        return v == null ? def : v;
    }

    public static int num(Context c, String k, int def) {
        return sp(c).getInt(k, def);
    }

    public static boolean bool(Context c, String k, boolean def) {
        return sp(c).getBoolean(k, def);
    }

    public static boolean save(Context c, String server, String key, String albumId, String albumName,
                            int interval, boolean fill, boolean boot) {
        return sp(c).edit()
                .putString(SERVER, server == null ? "" : server.trim())
                .putString(KEY, key == null ? "" : key.trim())
                .putString(ALBUM_ID, albumId == null ? "" : albumId)
                .putString(ALBUM_NAME, albumName == null ? "" : albumName)
                .putInt(INTERVAL, interval)
                .putBoolean(FILL, fill)
                .putBoolean(BOOT, boot)
                .commit();
    }

    /** True when there is enough configuration to start a slideshow. */
    public static boolean configured(Context c) {
        String s = str(c, SERVER, "");
        String k = str(c, KEY, "");
        return s.length() > 7 && k.length() > 7;
    }
}

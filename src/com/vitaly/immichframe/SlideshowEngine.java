package com.vitaly.immichframe;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Two ImageViews, one prefetch thread, crossfade on a timer.
 * Decoding happens off the UI thread; at most PREFETCH bitmaps are held.
 */
public class SlideshowEngine {
    private static final String TAG = "ImmichFrame";
    private static final int PREFETCH = 2;
    private static final int FADE_MS = 800;
    private static final int MIN_INTERVAL_MS = 2000;
    /** Consecutive transient failures before the screen admits something is wrong. */
    private static final int SHOW_AFTER = 3;

    public interface Listener {
        void onError(String msg);

        void onPhoto(String assetId);
    }

    private final FrameLayout host;
    private final ImageView[] views = new ImageView[2];
    private final Bitmap[] bits = new Bitmap[2];
    private int front = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final ArrayDeque<Bitmap> cache = new ArrayDeque<Bitmap>();

    private volatile boolean running;
    private Thread worker;
    private Immich api;
    private String albumId;
    private int intervalMs = 5000;
    private boolean fill = true;
    private int targetW = 720;
    private int targetH = 1280;
    private final Listener listener;
    private boolean errorShowing;

    public SlideshowEngine(FrameLayout host, Listener listener) {
        this.host = host;
        this.listener = listener;
        for (int i = 0; i < 2; i++) {
            ImageView iv = new ImageView(host.getContext());
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundColor(0xFF000000);
            iv.setClickable(false);
            iv.setFocusable(false);
            host.addView(iv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            iv.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                public void onLayoutChange(View v, int l, int t, int r, int b,
                                           int ol, int ot, int or, int ob) {
                    if (views[0] == v) {
                        applyMatrix((ImageView) v, bits[0]);
                    } else if (views[1] == v) {
                        applyMatrix((ImageView) v, bits[1]);
                    }
                }
            });
            views[i] = iv;
        }
        DisplayMetrics dm = host.getResources().getDisplayMetrics();
        targetW = dm.widthPixels;
        targetH = dm.heightPixels;
    }

    public void setFill(boolean fillScreen) {
        this.fill = fillScreen;
    }

    public void start(Immich api, String albumId, int intervalMs) {
        stop();
        this.api = api;
        this.albumId = albumId;
        this.intervalMs = Math.max(MIN_INTERVAL_MS, intervalMs);
        android.util.Log.i("ImmichFrame", "start fill=" + fill + " interval=" + this.intervalMs
                + " album=" + (albumId == null ? "ALL" : albumId));
        this.running = true;
        ui.post(tick);
        Thread t = new Thread(new Runnable() {
            public void run() {
                produce();
            }
        }, "immich-prefetch");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    public void stop() {
        running = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        ui.removeCallbacks(tick);
        ui.removeCallbacksAndMessages(null);
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
        }
        for (int i = 0; i < 2; i++) {
            views[i].clearAnimation();
            views[i].setImageDrawable(null);
            recycle(bits[i]);
            bits[i] = null;
        }
        synchronized (lock) {
            while (!cache.isEmpty()) {
                recycle(cache.pollFirst());
            }
        }
        front = 0;
    }

    private static void recycle(Bitmap b) {
        if (b == null || b.isRecycled()) {
            return;
        }
        try {
            b.recycle();
        } catch (Throwable ignored) {
        }
    }

    /** UI thread: show the next prefetched bitmap, or retry soon if none is ready. */
    private final Runnable tick = new Runnable() {
        public void run() {
            if (!running) {
                return;
            }
            Bitmap bm = null;
            synchronized (lock) {
                bm = cache.pollFirst();
                if (bm != null) {
                    lock.notifyAll();
                }
            }
            if (bm != null) {
                show(bm);
                if (listener != null) {
                    listener.onPhoto(null);
                }
                ui.postDelayed(this, intervalMs);
            } else {
                ui.postDelayed(this, 700);
            }
        }
    };

    private void show(final Bitmap bm) {
        final int nf = 1 - front;
        final ImageView to = views[nf];
        final ImageView from = views[front];
        final Bitmap old = bits[nf];
        bits[nf] = bm;
        to.setScaleType(ImageView.ScaleType.MATRIX);
        to.setImageBitmap(bm);
        applyMatrix(to, bm);
        to.setAlpha(1f);
        to.bringToFront();
        front = nf;
        if (from.getDrawable() == null) {
            recycle(old);
            return;
        }
        AlphaAnimation a = new AlphaAnimation(0f, 1f);
        a.setDuration(FADE_MS);
        to.startAnimation(a);
        ui.postDelayed(new Runnable() {
            public void run() {
                from.setImageDrawable(null);
                recycle(old);
            }
        }, FADE_MS + 150);
    }

    /** Scale the bitmap so it covers the view exactly (crop) or fits inside it. */
    private void applyMatrix(ImageView v, Bitmap bm) {
        if (bm == null || v.getWidth() == 0 || v.getHeight() == 0) {
            return;
        }
        float sx = (float) v.getWidth() / bm.getWidth();
        float sy = (float) v.getHeight() / bm.getHeight();
        float s = fill ? Math.max(sx, sy) : Math.min(sx, sy);
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate((v.getWidth() - bm.getWidth() * s) / 2f,
                (v.getHeight() - bm.getHeight() * s) / 2f);
        v.setImageMatrix(m);
    }

    /** Worker thread: keeps up to PREFETCH decoded bitmaps ready. */
    private void produce() {
        int backoff = 0;
        int fails = 0;
        while (running) {
            synchronized (lock) {
                while (running && cache.size() >= PREFETCH) {
                    try {
                        lock.wait(400);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!running) {
                    return;
                }
            }
            try {
                List<String> ids = api.randomIds(12, albumId);
                if (ids.isEmpty()) {
                    throw new Immich.Http(0, "no photos in this album");
                }
                for (int i = 0; i < ids.size() && running; i++) {
                    byte[] raw = api.preview(ids.get(i));
                    Bitmap bm = decode(raw);
                    if (bm == null) {
                        continue;
                    }
                    boolean kept = false;
                    synchronized (lock) {
                        if (running && cache.size() < PREFETCH) {
                            cache.addLast(bm);
                            kept = true;
                            lock.notifyAll();
                        }
                    }
                    if (!kept) {
                        recycle(bm);
                        break;
                    }
                    if (backoff > 0 || fails > 0) {
                        backoff = 0;
                        fails = 0;
                        notifyError(null);
                    }
                }
            } catch (Exception e) {
                if (!running) {
                    return;
                }
                fails++;
                boolean hard = isHard(e);
                long wait;
                if (!hard && fails < SHOW_AFTER) {
                    // transient (dropped socket, timeout): the cache keeps playing, stay quiet
                    backoff = 0;
                    wait = 2000;
                    Log.w(TAG, "transient failure " + fails + "/" + SHOW_AFTER + ": " + describe(e));
                } else {
                    backoff = backoff == 0 ? 5000 : Math.min(backoff * 2, 60000);
                    wait = backoff;
                    notifyError(describe(e) + " - retry " + (wait / 1000) + "s | hold the screen for settings");
                }
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /** Config errors are deterministic - a single failure is already the truth. */
    private static boolean isHard(Exception e) {
        if (e instanceof Immich.Http) {
            int c = ((Immich.Http) e).code;
            return c == 400 || c == 401 || c == 403 || c == 404;
        }
        return false;
    }

    private static String describe(Exception e) {
        if (e instanceof Immich.Http) {
            int c = ((Immich.Http) e).code;
            if (c == 401 || c == 403) {
                return "API key rejected";
            }
            if (c == 400 || c == 404) {
                return "album not found or no access";
            }
            return e.getMessage();
        }
        if (e instanceof java.io.EOFException) {
            return "connection dropped";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            String extra = Tls.problem();
            return "TLS handshake failed"
                    + (extra == null ? "" : " (" + extra + ")")
                    + " - check the certificate or use http:// on a trusted LAN";
        }
        String m = e.getMessage();
        String name = e.getClass().getSimpleName();
        return m == null || m.length() == 0 ? name : name + ": " + m;
    }

    private void notifyError(final String msg) {
        if (listener == null) {
            return;
        }
        if (msg == null && !errorShowing) {
            return;
        }
        errorShowing = msg != null;
        ui.post(new Runnable() {
            public void run() {
                listener.onError(msg);
            }
        });
    }

    private Bitmap decode(byte[] raw) {
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) {
            Log.w(TAG, "undecodable image, " + raw.length + " bytes");
            return null;
        }
        int s = 1;
        while ((probe.outWidth / (s * 2) >= targetW) || (probe.outHeight / (s * 2) >= targetH)) {
            s *= 2;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = s;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            Bitmap bm = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (bm == null) {
                Log.w(TAG, "decode returned null (sample " + s + ")");
            }
            return bm;
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "OOM decoding " + probe.outWidth + "x" + probe.outHeight);
            return null;
        }
    }
}

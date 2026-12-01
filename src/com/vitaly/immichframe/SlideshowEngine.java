package com.vitaly.immichframe;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayDeque;
import java.util.ArrayList;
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
    /** Candidates fetched per round: enough to find a pair even in a mixed album. */
    private static final int POOL = 24;
    /** How many shown frames the back button can walk through (metadata only). */
    private static final int MAX_TRAIL = 40;

    /** A finished screen: the composed bitmap plus the assets it was made from. */
    static final class Frame {
        final Bitmap bm;
        final List<Immich.Asset> items;

        Frame(Bitmap bm, List<Immich.Asset> items) {
            this.bm = bm;
            this.items = items;
        }
    }

    public interface Listener {
        void onError(String msg);

        /** Text for the info bar: the file name(s) and capture time of what is on screen. */
        void onPhoto(String info);
    }

    private final FrameLayout host;
    private final ImageView[] views = new ImageView[2];
    private final Bitmap[] bits = new Bitmap[2];
    private int front = 0;
    /** Bumped by every show(); a pending fade cleanup clears its view only if no newer frame took over. */
    private int fadeGen = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final ArrayDeque<Frame> cache = new ArrayDeque<Frame>();
    /** Frames already shown, oldest first, so "back" can return to a real photo. */
    private final List<List<Immich.Asset>> trail = new ArrayList<List<Immich.Asset>>();
    private int pos = -1;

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
    private volatile boolean paused;
    private volatile boolean stepping;
    private volatile String info = "";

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

    /** Freeze the slideshow on the current photo. The prefetch thread keeps one ready. */
    public void pause() {
        paused = true;
        ui.removeCallbacks(tick);
        Log.i(TAG, "state: paused");
    }

    public void resume() {
        paused = false;
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 300);
        Log.i(TAG, "state: resumed");
    }

    public boolean isPaused() {
        return paused;
    }

    /** File name(s) and time of the photo on screen. */
    public String currentInfo() {
        return info;
    }

    /**
     * Manual step: -1 goes back through what was already shown, +1 goes forward and,
     * past the newest photo, takes the next prefetched one. Works while paused.
     */
    public void step(final int dir) {
        if (!running || stepping) {
            return;
        }
        List<Immich.Asset> items = null;
        if (dir < 0) {
            synchronized (lock) {
                if (pos <= 0) {
                    Log.i(TAG, "step back: at the oldest photo");
                    return;
                }
                pos--;
                items = trail.get(pos);
            }
        } else {
            synchronized (lock) {
                if (pos >= 0 && pos < trail.size() - 1) {
                    pos++;
                    items = trail.get(pos);
                }
            }
            if (items == null) {
                Frame f = pollFrame();
                if (f == null) {
                    Log.i(TAG, "step forward: nothing prefetched yet");
                    return;
                }
                ui.removeCallbacks(tick);
                show(f, true);
                if (!paused) {
                    ui.postDelayed(tick, intervalMs);
                }
                return;
            }
        }
        render(items, false);
    }

    /** Download the photos of one already-seen frame again and put it back on screen. */
    private void render(final List<Immich.Asset> items, final boolean record) {
        final boolean only = items.size() < 2;
        stepping = true;
        ui.removeCallbacks(tick);
        Thread t = new Thread(new Runnable() {
            public void run() {
                Bitmap bm = null;
                try {
                    bm = only ? decode(api.preview(items.get(0).id), viewW(), viewH())
                            : pair(items.get(0), items.get(1));
                } catch (Exception e) {
                    Log.w(TAG, "step failed: " + describe(e));
                }
                final Bitmap out = bm;
                ui.post(new Runnable() {
                    public void run() {
                        stepping = false;
                        if (!running) {
                            recycle(out);
                            return;
                        }
                        if (out != null) {
                            show(new Frame(out, items), record);
                        }
                        if (!paused) {
                            ui.removeCallbacks(tick);
                            ui.postDelayed(tick, intervalMs);
                        }
                    }
                });
            }
        }, "immich-step");
        t.setDaemon(true);
        t.start();
    }

    /** Push a shown frame onto the trail, dropping any forward branch after a step back. */
    private void remember(List<Immich.Asset> items) {
        synchronized (lock) {
            while (trail.size() > pos + 1) {
                trail.remove(trail.size() - 1);
            }
            trail.add(items);
            if (trail.size() > MAX_TRAIL) {
                trail.remove(0);
            }
            pos = trail.size() - 1;
        }
    }

    private static String describe(List<Immich.Asset> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append("      ");
            }
            sb.append(items.get(i).label());
        }
        return sb.toString();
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
                recycle(cache.pollFirst().bm);
            }
            trail.clear();
            pos = -1;
        }
        info = "";
        paused = false;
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
            if (!running || paused) {
                return;
            }
            Frame f = pollFrame();
            if (f != null) {
                show(f, true);
                ui.postDelayed(this, intervalMs);
            } else {
                ui.postDelayed(this, 700);
            }
        }
    };

    private Frame pollFrame() {
        synchronized (lock) {
            Frame f = cache.pollFirst();
            if (f != null) {
                lock.notifyAll();
            }
            return f;
        }
    }

    private void show(final Frame frame, final boolean record) {
        final Bitmap bm = frame.bm;
        info = describe(frame.items);
        if (record) {
            remember(frame.items);
        }
        Log.i(TAG, "shown: " + info + (paused ? "  [paused]" : ""));
        if (listener != null) {
            listener.onPhoto(info);
        }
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
        // Two frames inside one fade: the target view of the first show is the outgoing view
        // of this one, so a blind cleanup would wipe the newer image and leave a black screen.
        final int myGen = ++fadeGen;
        ui.postDelayed(new Runnable() {
            public void run() {
                if (myGen == fadeGen) {
                    from.setImageDrawable(null);
                }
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
                List<Immich.Asset> cands = api.random(POOL, albumId);
                if (cands.isEmpty()) {
                    throw new Immich.Http(0, "no photos in this album");
                }
                List<int[]> frames = plan(cands);
                Log.i(TAG, "round: " + cands.size() + " candidates -> " + frames.size()
                        + " frames at " + viewW() + "x" + viewH());
                for (int f = 0; f < frames.size() && running; f++) {
                    int[] pick = frames.get(f);
                    List<Immich.Asset> items;
                    Bitmap bm;
                    if (pick.length == 2) {
                        items = java.util.Arrays.asList(cands.get(pick[0]), cands.get(pick[1]));
                        bm = pair(items.get(0), items.get(1));
                    } else {
                        items = java.util.Collections.singletonList(cands.get(pick[0]));
                        bm = decode(api.preview(cands.get(pick[0]).id), viewW(), viewH());
                    }
                    if (bm == null) {
                        continue;
                    }
                    Log.i(TAG, "frame " + (pick.length == 2 ? "pair" : "single") + " "
                            + bm.getWidth() + "x" + bm.getHeight());
                    boolean kept = false;
                    synchronized (lock) {
                        if (running && cache.size() < PREFETCH) {
                            cache.addLast(new Frame(bm, items));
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

    /** Screen size in the orientation the frame is actually using. */
    private int viewW() {
        int w = views[0].getWidth();
        if (w > 0) {
            return w;
        }
        return screenWide() ? Math.max(targetW, targetH) : Math.min(targetW, targetH);
    }

    private int viewH() {
        int h = views[0].getHeight();
        if (h > 0) {
            return h;
        }
        return screenWide() ? Math.min(targetW, targetH) : Math.max(targetW, targetH);
    }

    /** Orientation of the frame, known even before the ImageViews are laid out. */
    private boolean screenWide() {
        int w = views[0].getWidth(), h = views[0].getHeight();
        if (w > 0 && h > 0) {
            return w > h;
        }
        return host.getContext().getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    /**
     * Decide what the next frames look like before anything is downloaded: a photo whose
     * orientation fights the frame gets a partner, everything else stands alone.
     */
    private List<int[]> plan(List<Immich.Asset> cands) {
        boolean[] used = new boolean[cands.size()];
        List<int[]> frames = new ArrayList<int[]>();
        for (int i = 0; i < cands.size(); i++) {
            if (used[i]) {
                continue;
            }
            used[i] = true;
            int j = pairWanted(cands.get(i)) ? partner(cands, used, i) : -1;
            if (j >= 0) {
                used[j] = true;
                frames.add(new int[]{i, j});
            } else {
                frames.add(new int[]{i});
            }
        }
        return frames;
    }

    /**
     * A photo is worth pairing when it is tall on a wide frame (or wide on a tall
     * frame) and nothing is being cropped to fill the screen anyway.
     */
    private boolean pairWanted(Immich.Asset a) {
        if (a == null || !a.sized()) {
            return false;
        }
        int w = viewW(), h = viewH();
        if (w <= 0 || h <= 0) {
            return false;
        }
        return screenWide() != (a.w > a.h);
    }

    private int partner(List<Immich.Asset> cands, boolean[] used, int from) {
        for (int j = from + 1; j < cands.size(); j++) {
            if (!used[j] && pairWanted(cands.get(j))) {
                return j;
            }
        }
        return -1;
    }

    /** Download both photos at half width and compose them into a single frame. */
    private Bitmap pair(Immich.Asset a, Immich.Asset b) throws java.io.IOException {
        Bitmap x = decode(api.preview(a.id), viewW() / 2, viewH());
        if (x == null) {
            return null;
        }
        Bitmap y = decode(api.preview(b.id), viewW() / 2, viewH());
        if (y == null) {
            recycle(x);
            return null;
        }
        Bitmap out = compose(x, y);
        recycle(x);
        recycle(y);
        return out;
    }

    /**
     * Draw two photos into one screen-sized bitmap, split along the frame's long edge.
     * With fill on, the split is proportional to each aspect and every box is covered, so
     * the result has no black at all; both photos lose the same fraction to the crop.
     */
    private Bitmap compose(Bitmap a, Bitmap b) {
        int w = viewW(), h = viewH();
        if (w <= 0 || h <= 0) {
            return null;
        }
        Bitmap out;
        try {
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "OOM composing " + w + "x" + h);
            return null;
        }
        Canvas c = new Canvas(out);
        c.drawColor(0xFF000000);
        boolean columns = w >= h;
        double ra = (double) a.getWidth() / a.getHeight();
        double rb = (double) b.getWidth() / b.getHeight();
        double[] bw = new double[2];
        double[] bh = new double[2];
        if (fill) {
            // Boxes span the short axis; the long axis is split by aspect so that a 2:3
            // and a 3:4 portrait are cropped by the same percentage.
            double sa = columns ? ra : 1 / ra;
            double sb = columns ? rb : 1 / rb;
            int total = columns ? w : h;
            int s1 = (int) Math.round(total * sa / (sa + sb));
            int s2 = total - s1;
            bw[0] = columns ? s1 : w;
            bw[1] = columns ? s2 : w;
            bh[0] = columns ? h : s1;
            bh[1] = columns ? h : s2;
        } else if (columns) {
            // Fit: one common height so the pair lines up, then pack and centre.
            double hh = Math.min(h, w / (ra + rb));
            bw[0] = ra * hh;
            bw[1] = rb * hh;
            bh[0] = bh[1] = hh;
        } else {
            double k = Math.min(1.0, h / (w * (1 / ra + 1 / rb)));
            bw[0] = bw[1] = w * k;
            bh[0] = bw[0] / ra;
            bh[1] = bw[1] / rb;
        }
        double long0 = columns ? bw[0] : bh[0];
        double long1 = columns ? bw[1] : bh[1];
        double start = ((columns ? w : h) - (long0 + long1)) / 2;
        int x0 = columns ? (int) Math.round(start) : 0;
        int y0 = columns ? 0 : (int) Math.round(start);
        int x1 = columns ? (int) Math.round(start + long0) : 0;
        int y1 = columns ? 0 : (int) Math.round(start + long0);
        place(c, a, x0, y0, (int) Math.round(bw[0]), (int) Math.round(bh[0]));
        place(c, b, x1, y1, (int) Math.round(bw[1]), (int) Math.round(bh[1]));
        Log.i(TAG, "paired " + a.getWidth() + "x" + a.getHeight() + " + "
                + b.getWidth() + "x" + b.getHeight() + " -> " + w + "x" + h
                + (fill ? " crop" : " fit"));
        return out;
    }

    /** Draw one photo into its box, cropping or fitting, clipped so it cannot bleed over. */
    private void place(Canvas c, Bitmap bm, int left, int top, int w, int h) {
        int save = c.save();
        c.clipRect(left, top, left + w, top + h);
        float s = fill ? Math.max((float) w / bm.getWidth(), (float) h / bm.getHeight())
                : Math.min((float) w / bm.getWidth(), (float) h / bm.getHeight());
        int dw = Math.round(bm.getWidth() * s);
        int dh = Math.round(bm.getHeight() * s);
        int dl = left + (w - dw) / 2;
        int dt = top + (h - dh) / 2;
        c.drawBitmap(bm, null, new Rect(dl, dt, dl + dw, dt + dh), null);
        c.restoreToCount(save);
    }


    private Bitmap decode(byte[] raw) {
        return decode(raw, targetW, targetH);
    }

    /** Decode with an explicit size budget; paired photos only need half the width. */
    private Bitmap decode(byte[] raw, int maxW, int maxH) {
        maxW = Math.max(1, maxW);
        maxH = Math.max(1, maxH);
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) {
            Log.w(TAG, "undecodable image, " + raw.length + " bytes");
            return null;
        }
        int s = 1;
        while ((probe.outWidth / (s * 2) >= maxW) || (probe.outHeight / (s * 2) >= maxH)) {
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

package com.vitaly.immichframe;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One activity, two screens: the slideshow and the settings form.
 * Slideshow is chrome-less: tap the middle to pause and see what is on screen (with the
 * Settings button), tap the left or right third to step to the previous / next photo.
 */
public class MainActivity extends Activity implements SlideshowEngine.Listener {

    private FrameLayout root;
    private FrameLayout showRoot;
    private LinearLayout bar;
    private TextView infoText;
    private TextView subText;
    private TextView errText;
    private SlideshowEngine engine;
    private SettingsScreen settings;
    private boolean settingsOpen;

    private final Handler ui = new Handler();
    private boolean longFired;

    private final Runnable longPress = new Runnable() {
        public void run() {
            longFired = true;
            openSettings();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Tls.init(getApplicationContext());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Draw above the keyguard so the frame is visible straight after boot / unlock.
        // Do NOT add FLAG_DISMISS_KEYGUARD: on 4.x the window that dismisses the keyguard
        // swallows the dismissing touch, so the first tap on a sleeping frame did nothing.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        // No KeyguardLock here: disableKeyguard() makes this window the keyguard
        // dismisser, and on 4.2 the touching-down that dismisses the keyguard is
        // swallowed - the first tap after boot did nothing. SHOW_WHEN_LOCKED alone
        // keeps the keyguard underneath (never shown, since the window is opaque)
        // and all touches come to the frame.

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        setContentView(root);

        showRoot = new FrameLayout(this);
        showRoot.setBackgroundColor(0xFF000000);
        showRoot.setClickable(true);
        showRoot.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean moved;

            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        downY = e.getY();
                        moved = false;
                        longFired = false;
                        ui.postDelayed(longPress, 700);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getX() - downX) > dp(24) || Math.abs(e.getY() - downY) > dp(24)) {
                            moved = true;
                            ui.removeCallbacks(longPress);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        ui.removeCallbacks(longPress);
                        if (!moved && !longFired) {
                            tap(e.getX(), v.getWidth());
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        ui.removeCallbacks(longPress);
                        return true;
                }
                return false;
            }
        });
        root.addView(showRoot, new FrameLayout.LayoutParams(-1, -1));

        buildBar();
        buildError();

        if (Cfg.configured(this)) {
            startShow();
        } else {
            openSettings();
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void buildBar() {
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xCC000000);
        bar.setPadding(dp(12), dp(8), dp(8), dp(8));
        bar.setVisibility(View.GONE);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        infoText = new TextView(this);
        infoText.setTextColor(0xFFEEEEEE);
        infoText.setTextSize(15);
        subText = new TextView(this);
        subText.setTextColor(0xFFAAAAAA);
        subText.setTextSize(12);
        col.addView(infoText);
        col.addView(subText);
        bar.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

        Button b = new Button(this);
        b.setText("Settings");
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openSettings();
            }
        });
        bar.addView(b);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.TOP;
        root.addView(bar, lp);
    }

    private void buildError() {
        errText = new TextView(this);
        errText.setTextColor(0xFFFF8080);
        errText.setTextSize(13);
        errText.setBackgroundColor(0xCC000000);
        errText.setPadding(dp(12), dp(10), dp(12), dp(10));
        errText.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.BOTTOM;
        root.addView(errText, lp);
    }

    /** Middle of the screen: pause and show what is on screen, or resume. */
    private void togglePause() {
        if (engine == null) {
            openSettings();
            return;
        }
        if (bar.getVisibility() == View.VISIBLE) {
            bar.setVisibility(View.GONE);
            engine.resume();
        } else {
            engine.pause();
            updateInfo();
            bar.setVisibility(View.VISIBLE);
        }
    }

    /** Left third goes back, right third goes forward; both work paused or live. */
    private void tap(float x, int width) {
        if (width <= 0) {
            return;
        }
        String zone;
        if (x < width * 0.33f) {
            zone = "back";
            step(-1);
        } else if (x > width * 0.67f) {
            zone = "forward";
            step(1);
        } else {
            zone = "pause";
            togglePause();
        }
        Log.i("ImmichFrame", "tap x=" + (int) x + "/" + width + " -> " + zone
                + (engine == null ? " (no engine)" : ""));
    }

    private void step(int dir) {
        if (engine == null) {
            return;
        }
        engine.step(dir);
        if (bar.getVisibility() != View.VISIBLE && engine.isPaused()) {
            updateInfo();
            bar.setVisibility(View.VISIBLE);
        }
    }

    private void updateInfo() {
        if (engine != null) {
            String i = engine.currentInfo();
            infoText.setText(i.length() == 0 ? "Loading..." : i);
        }
        subText.setText(subLine());
    }

    private String subLine() {
        String album = Cfg.str(this, Cfg.ALBUM_NAME, "");
        if (album.length() == 0) {
            album = "All photos";
        }
        int sec = Cfg.num(this, Cfg.INTERVAL, 5);
        return (engine != null && engine.isPaused() ? "PAUSED  ·  " : "")
                + album + "  ·  " + sec + "s  ·  " + Cfg.str(this, Cfg.SERVER, "");
    }

    private void startShow() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        showRoot.removeAllViews();
        String albumId = Cfg.str(this, Cfg.ALBUM_ID, "");
        if (albumId.length() == 0) {
            albumId = null;
        }
        try {
            engine = new SlideshowEngine(showRoot, this);
            engine.setFill(Cfg.bool(this, Cfg.FILL, true));
            engine.start(new Immich(Cfg.str(this, Cfg.SERVER, ""), Cfg.str(this, Cfg.KEY, "")),
                    albumId, Cfg.num(this, Cfg.INTERVAL, 5) * 1000);
        } catch (Exception e) {
            engine = null;
            showError("Bad server address: " + e.getMessage());
        }
        updateInfo();
    }

    private void openSettings() {
        settingsOpen = true;
        ui.removeCallbacks(longPress);
        bar.setVisibility(View.GONE);
        errText.setVisibility(View.GONE);
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        showRoot.removeAllViews();
        // A fresh form every time: a cached one keeps the text it was built with, so a
        // changed and saved value would come back as the old one on the next open.
        settings = new SettingsScreen(this, new SettingsScreen.Done() {
            public void onDone() {
                closeSettings();
            }
        });
        if (settings.root.getParent() != null) {
            ((FrameLayout) settings.root.getParent()).removeView(settings.root);
        }
        root.addView(settings.root, new FrameLayout.LayoutParams(-1, -1));
    }

    private void closeSettings() {
        settingsOpen = false;
        if (settings != null && settings.root.getParent() != null) {
            root.removeView(settings.root);
        }
        startShow();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (settingsOpen) {
                if (Cfg.configured(this)) {
                    closeSettings();
                } else {
                    finish();
                }
                return true;
            }
            if (bar.getVisibility() == View.VISIBLE) {
                bar.setVisibility(View.GONE);
                if (engine != null) {
                    engine.resume();
                }
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LOW_PROFILE);
        }
    }

    @Override
    protected void onDestroy() {
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        super.onDestroy();
    }

    public void onError(String msg) {
        if (msg == null) {
            errText.setVisibility(View.GONE);
        } else {
            showError(msg);
        }
    }

    public void onPhoto(String info) {
        if (infoText != null && bar.getVisibility() == View.VISIBLE) {
            infoText.setText(info);
            subText.setText(subLine());
        }
    }

    private void showError(String msg) {
        errText.setText(msg);
        errText.setVisibility(View.VISIBLE);
    }
}

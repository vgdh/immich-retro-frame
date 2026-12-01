package com.vitaly.immichframe;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Programmatic settings form (no layout XML, keeps the build chain simple). */
public class SettingsScreen {

    public interface Done {
        void onDone();
    }

    public final FrameLayout root;

    private final Activity act;
    private final Done done;
    private final float d;

    private static final String TAG = "ImmichFrame";

    private ScrollView sc;
    private EditText etServer;
    private EditText etKey;
    private EditText etInterval;
    private Spinner spAlbums;
    private TextView tvStatus;
    private CheckBox cbFill;
    private CheckBox cbBoot;

    private final List<String> names = new ArrayList<String>();
    private final List<String> ids = new ArrayList<String>();
    private ArrayAdapter<String> adapter;

    public SettingsScreen(Activity act, Done done) {
        this.act = act;
        this.done = done;
        this.d = act.getResources().getDisplayMetrics().density;
        this.root = new FrameLayout(act);
        root.setBackgroundColor(0xFF000000);
        root.addView(build(), new FrameLayout.LayoutParams(-1, -1));
    }

    private int dp(float v) {
        return (int) (v * d + 0.5f);
    }

    private TextView label(String text) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(0xFFBBBBBB);
        t.setTextSize(12);
        int p = dp(6);
        t.setPadding(0, p, 0, dp(2));
        return t;
    }

    private EditText field(String hint, String value, int inputType) {
        EditText e = new EditText(act);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(0xFF000000);
        e.setHintTextColor(0xFF808080);
        e.setTextSize(14);
        e.setInputType(inputType);
        return e;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private View build() {
        sc = new ScrollView(act);
        sc.setBackgroundColor(0xFF000000);
        LinearLayout form = new LinearLayout(act);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = dp(10);
        form.setPadding(p, p, p, p);

        TextView title = new TextView(act);
        title.setText("Immich Frame");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(18);
        form.addView(title);

        TextView sub = new TextView(act);
        sub.setText("Plain HTTP only: Android 4.x cannot validate modern TLS certificates.");
        sub.setTextColor(0xFF999999);
        sub.setTextSize(11);
        sub.setPadding(0, dp(2), 0, dp(6));
        form.addView(sub);

        // Save sits above the fields: with the keyboard up it covers everything below
        // ~y300 on this 720p panel, so a footer button hides exactly when it is needed.
        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(2), 0, 0);
        actions.addView(button("Save and start", new View.OnClickListener() {
            public void onClick(View v) {
                save();
            }
        }));
        actions.addView(button("Test connection", new View.OnClickListener() {
            public void onClick(View v) {
                test();
            }
        }));
        form.addView(actions);

        tvStatus = new TextView(act);
        tvStatus.setTextSize(12);
        tvStatus.setTextColor(0xFF88CC88);
        tvStatus.setPadding(0, dp(2), 0, dp(2));
        form.addView(tvStatus);

        // Row 1: server and API key side by side.
        LinearLayout r1 = new LinearLayout(act);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setPadding(0, dp(4), 0, 0);
        LinearLayout col1 = new LinearLayout(act);
        col1.setOrientation(LinearLayout.VERTICAL);
        col1.addView(label("Server (no port if it is on 80)"));
        etServer = field("http://immich.local:2283", Cfg.str(act, Cfg.SERVER, ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        col1.addView(etServer, new LinearLayout.LayoutParams(-1, dp(42)));
        LinearLayout col2 = new LinearLayout(act);
        col2.setOrientation(LinearLayout.VERTICAL);
        col2.addView(label("API key (Account settings -> API keys)"));
        etKey = field("x-api-key value", Cfg.str(act, Cfg.KEY, ""),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etKey.setImeOptions(EditorInfo.IME_ACTION_DONE);
        etKey.setOnEditorActionListener(doneOnIme());
        etKey.setOnFocusChangeListener(focusLog("key"));
        col2.addView(etKey, new LinearLayout.LayoutParams(-1, dp(42)));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1f);
        half.rightMargin = dp(8);
        r1.addView(col1, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, -2, 1f);
        r1.addView(col2, half2);
        form.addView(r1);

        // Row 2: load button, album spinner and interval on one line.
        LinearLayout r2 = new LinearLayout(act);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        r2.setPadding(0, dp(10), 0, 0);
        r2.addView(button("Load albums", new View.OnClickListener() {
            public void onClick(View v) {
                loadAlbums();
            }
        }));
        spAlbums = new Spinner(act);
        names.add("All photos");
        ids.add("");
        // A fresh form has no album list, so open on the album actually in use instead of
        // a misleading "All photos". Its name is all we need as a stand-in for the entry.
        String savedId = Cfg.str(act, Cfg.ALBUM_ID, "");
        String savedName = Cfg.str(act, Cfg.ALBUM_NAME, "");
        if (savedId.length() > 0 && savedName.length() > 0) {
            names.add(savedName);
            ids.add(savedId);
        }
        adapter = new ArrayAdapter<String>(act, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spAlbums.setAdapter(adapter);
        spAlbums.setSelection(names.size() - 1);
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        spinLp.leftMargin = dp(10);
        r2.addView(spAlbums, spinLp);
        TextView every = new TextView(act);
        every.setText("every");
        every.setTextColor(0xFFBBBBBB);
        every.setTextSize(12);
        every.setPadding(dp(10), 0, dp(6), 0);
        r2.addView(every);
        etInterval = field("5", String.valueOf(Cfg.num(act, Cfg.INTERVAL, 5)),
                InputType.TYPE_CLASS_NUMBER);
        etInterval.setImeOptions(EditorInfo.IME_ACTION_DONE);
        etInterval.setOnEditorActionListener(doneOnIme());
        etInterval.setOnFocusChangeListener(focusLog("interval"));
        r2.addView(etInterval, new LinearLayout.LayoutParams(dp(64), dp(42)));
        TextView secs = new TextView(act);
        secs.setText("s");
        secs.setTextColor(0xFFBBBBBB);
        secs.setTextSize(12);
        secs.setPadding(dp(6), 0, 0, 0);
        r2.addView(secs);
        form.addView(r2);

        // Row 3: both options side by side.
        LinearLayout r3 = new LinearLayout(act);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        r3.setPadding(0, dp(8), 0, 0);
        cbFill = new CheckBox(act);
        cbFill.setText("Fill the screen (crop the edges)");
        cbFill.setTextColor(0xFFFFFFFF);
        cbFill.setTextSize(12);
        cbFill.setChecked(Cfg.bool(act, Cfg.FILL, true));
        cbBoot = new CheckBox(act);
        cbBoot.setText("Start after the phone boots");
        cbBoot.setTextColor(0xFFFFFFFF);
        cbBoot.setTextSize(12);
        cbBoot.setChecked(Cfg.bool(act, Cfg.BOOT, true));
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, -2, 1f);
        b1.rightMargin = dp(8);
        r3.addView(cbFill, b1);
        r3.addView(cbBoot, new LinearLayout.LayoutParams(0, -2, 1f));
        form.addView(r3);

        sc.setFillViewport(false);
        sc.addView(form, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        return sc;
    }

    private Immich api() throws Exception {
        return new Immich(etServer.getText().toString(), etKey.getText().toString());
    }

    private void setStatus(final String msg, final boolean ok) {
        act.runOnUiThread(new Runnable() {
            public void run() {
                tvStatus.setTextColor(ok ? 0xFF88CC88 : 0xFFFF8080);
                tvStatus.setText(msg);
            }
        });
    }

    /**
     * A save that cannot proceed: hide the keyboard and scroll back to the top, so the
     * reason is on screen. Without this the viewport stays where the keyboard pushed it
     * and the user is left looking at the interval row with no idea why nothing happened.
     */
    private void warn(String msg) {
        hideKeyboard();
        setStatus(msg, false);
        if (sc != null) {
            sc.fullScroll(View.FOCUS_UP);
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager)
                act.getSystemService(Context.INPUT_METHOD_SERVICE);
        View focus = act.getCurrentFocus();
        if (imm != null && focus != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private void loadAlbums() {
        String server = etServer.getText().toString().trim();
        String key = etKey.getText().toString().trim();
        if (server.length() < 8 || key.length() < 8) {
            setStatus("Enter the server address and the API key first", false);
            return;
        }
        setStatus("loading albums...", true);
        new Thread(new Runnable() {
            public void run() {
                try {
                    List<Immich.Album> list = api().albums();
                    final List<Immich.Album> got = list;
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            fillAlbums(got);
                            setStatus(got.size() + " albums loaded", true);
                        }
                    });
                } catch (Exception e) {
                    // Never touch views off the UI thread: this used to kill the app
                    // whenever an album load failed.
                    final String msg = "albums: " + e.getMessage();
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            warn(msg);
                        }
                    });
                }
            }
        }, "immich-albums").start();
    }

    private void fillAlbums(List<Immich.Album> list) {
        String saved = Cfg.str(act, Cfg.ALBUM_ID, "");
        names.clear();
        ids.clear();
        names.add("All photos");
        ids.add("");
        for (int i = 0; i < list.size(); i++) {
            Immich.Album a = list.get(i);
            names.add(a.name + "  (" + a.count + ")");
            ids.add(a.id);
        }
        adapter.notifyDataSetChanged();
        int idx = ids.indexOf(saved);
        if (idx >= 0) {
            spAlbums.setSelection(idx);
        }
    }

    private void test() {
        setStatus("testing...", true);
        new Thread(new Runnable() {
            public void run() {
                try {
                    Immich api = api();
                    String pong = api.ping();
                    int n = api.albums().size();
                    int random = api.random(1, null).size();
                    setStatus("OK - ping " + pong.trim() + ", " + n + " albums, random search works"
                            + (random == 0 ? " (no photos!)" : ""), random > 0);
                } catch (Exception e) {
                    setStatus("failed: " + e.getMessage(), false);
                }
            }
        }, "immich-test").start();
    }

    private View.OnFocusChangeListener focusLog(final String name) {
        return new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean hasFocus) {
                Log.i(TAG, "focus: " + name + "=" + hasFocus);
            }
        };
    }

    /**
     * The keyboard's action key saves too: on a 720p screen it is the obvious way out.
     * Take every action an IME might send as "go" - a phone keyboard that answers with
     * NEXT (or a bare ENTER, down or up) must not slide focus into the interval field.
     */
    private TextView.OnEditorActionListener doneOnIme() {
        return new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                Log.i(TAG, "ime: field=" + (v == etInterval ? "interval" : "key")
                        + " action=" + actionId + " event=" + (event == null ? "null"
                        : (event.getAction() == KeyEvent.ACTION_DOWN ? "down" : "up")
                        + "/" + event.getKeyCode()));
                boolean done = actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_NEXT
                        || actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEND
                        || actionId == EditorInfo.IME_ACTION_SEARCH
                        || actionId == EditorInfo.IME_ACTION_UNSPECIFIED && event == null
                        || event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
                if (done) {
                    save();
                    return true;
                }
                return false;
            }
        };
    }

    private void save() {
        String server = etServer.getText().toString().trim();
        String key = etKey.getText().toString().trim();
        if (server.length() < 8) {
            warn("Enter the server address, e.g. http://immich.local:2283");
            return;
        }
        if (key.length() < 8) {
            warn("Enter the API key");
            return;
        }
        int sec = 5;
        try {
            sec = Integer.parseInt(etInterval.getText().toString().trim());
        } catch (Exception ignored) {
        }
        if (sec < 2) {
            sec = 2;
        }
        if (sec > 3600) {
            sec = 3600;
        }
        int pos = spAlbums.getSelectedItemPosition();
        String albumId = pos >= 0 && pos < ids.size() ? ids.get(pos) : "";
        String albumName = pos >= 0 && pos < names.size() ? names.get(pos) : "All photos";
        if (ids.size() <= 1) {
            // Albums were not (re)loaded: keep whatever album was saved before,
            // so opening Settings and pressing Save cannot silently reset it.
            String keepId = Cfg.str(act, Cfg.ALBUM_ID, "");
            String keepName = Cfg.str(act, Cfg.ALBUM_NAME, "");
            if (keepName.length() > 0) {
                albumId = keepId;
                albumName = keepName;
            }
        }
        try {
            new Immich(server, key); // validate the address shape
        } catch (Exception e) {
            warn("Bad address: " + e.getMessage());
            return;
        }
        if (!Cfg.save(act, server, key, albumId, albumName, sec, cbFill.isChecked(), cbBoot.isChecked())) {
            warn("Could not write settings - storage problem?");
            return;
        }
        hideKeyboard();
        done.onDone();
    }

    @SuppressWarnings("unused")
    private static Context unused(Context c) {
        return c;
    }
}
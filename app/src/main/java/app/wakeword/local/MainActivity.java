package app.wakeword.local;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;
    private TextView access;
    private TextView report;
    private EditText phrases;
    private EditText from;
    private EditText to;
    private EditText buttonName;
    private SeekBar confidence;
    private CheckBox charging;
    private CheckBox onlyMe;
    private SeekBar similarity;
    private int shownSimilarity;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences p = Settings.prefs(this);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);

        status = text("", 18);

        text("Setup", 20);
        button("1. Allow microphone", this::askPermissions);
        button("2. Turn on button access", () ->
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        access = text("", 14);
        button("3. Battery: set this app to unrestricted", () ->
            startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));

        text("Your voice", 20);
        button("4. Teach it my voice (say the phrase 6 times)", () -> {
            if (!save()) return;
            if (!hasMicrophone()) { askPermissions(); return; }
            VoicePrint.startTraining(this);
            startListening();
        });
        text("Do this in a quiet room. Repeat it if you change the wake phrase. It stores numbers, not audio.", 14);
        onlyMe = new CheckBox(this);
        onlyMe.setText("Only respond to my voice");
        onlyMe.setChecked(VoicePrint.required(this));
        page.addView(onlyMe);
        text("Voice match: left accepts you more easily, right blocks other people more", 14);
        similarity = new SeekBar(this);
        similarity.setMax(100);
        shownSimilarity = p.getInt("similarity", 60);
        similarity.setProgress(shownSimilarity);
        page.addView(similarity);

        text("Listening", 20);
        button("Start listening", () -> { if (save()) startListening(); });
        button("Stop listening", () -> {
            stopService(new Intent(this, WakeService.class));
            VoicePrint.cancelTraining(this);
            Settings.status(this, "Stopped.");
        });

        text("Settings", 20);
        text("Wake phrases, separated by commas", 14);
        phrases = field(p.getString("phrases", Settings.DEFAULT_PHRASES), InputType.TYPE_CLASS_TEXT);
        text("Strictness: left hears you more easily, right avoids false starts", 14);
        confidence = new SeekBar(this);
        confidence.setMax(100);
        confidence.setProgress(p.getInt("confidence", 60));
        page.addView(confidence);
        charging = new CheckBox(this);
        charging.setText("Only listen while charging");
        charging.setChecked(Settings.chargingOnly(this));
        page.addView(charging);
        text("Listen from hour (0-23)", 14);
        from = field(String.valueOf(Settings.fromHour(this)), InputType.TYPE_CLASS_NUMBER);
        text("Until hour (1-24)", 14);
        to = field(String.valueOf(Settings.toHour(this)), InputType.TYPE_CLASS_NUMBER);
        text("Claude's voice button (empty = automatic; for a menu use: Button > Option)", 14);
        buttonName = field(p.getString("button", ""), InputType.TYPE_CLASS_TEXT);
        button("Save settings", () -> {
            if (save()) Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        });

        text("Testing", 20);
        button("Start a Claude voice call now", () -> { if (save()) VoiceButtonService.wake(this); });
        button("List the buttons in Claude", () -> VoiceButtonService.report(this));
        text("The list stays on this phone. It can include chat titles, so check it before sharing.", 14);
        report = text("", 14);
        report.setTextIsSelectable(true);
    }

    @Override protected void onResume() { super.onResume(); refresh.run(); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            SharedPreferences p = Settings.prefs(MainActivity.this);
            setIfChanged(status, p.getString("status", "Not started yet."));
            setIfChanged(access, VoiceButtonService.isOn() ? "Button access is on." : "Button access is off.");
            int learned = p.getInt("similarity", 60);
            if (learned != shownSimilarity) { // training just chose a new cutoff
                shownSimilarity = learned;
                similarity.setProgress(learned);
            }
            setIfChanged(report, p.getString("report", ""));
            handler.postDelayed(this, 1000);
        }
    };

    private static void setIfChanged(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private boolean hasMicrophone() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[] {
                Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS }, 1);
        } else {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1);
        }
    }

    private void startListening() {
        if (!hasMicrophone()) { askPermissions(); return; }
        startForegroundService(new Intent(this, WakeService.class).setAction(WakeService.RELOAD));
    }

    private boolean save() {
        int start;
        int end;
        try {
            start = Integer.parseInt(from.getText().toString().trim());
            end = Integer.parseInt(to.getText().toString().trim());
        } catch (NumberFormatException e) { start = -1; end = -1; }
        if (start < 0 || start > 23 || end < 1 || end > 24) {
            Toast.makeText(this, "Hours must be 0-23 and 1-24", Toast.LENGTH_LONG).show();
            return false;
        }
        shownSimilarity = similarity.getProgress();
        Settings.prefs(this).edit()
            .putBoolean("onlyMe", onlyMe.isChecked())
            .putInt("similarity", shownSimilarity)
            .putString("phrases", phrases.getText().toString())
            .putInt("confidence", confidence.getProgress())
            .putBoolean("charging", charging.isChecked())
            .putInt("from", start)
            .putInt("to", end)
            .putString("button", buttonName.getText().toString())
            .apply();
        return true;
    }

    private TextView text(String value, int size) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setPadding(0, size, 0, size / 3);
        page.addView(v);
        return v;
    }

    private void button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        page.addView(b);
    }

    private EditText field(String value, int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setText(value);
        page.addView(e);
        return e;
    }
}

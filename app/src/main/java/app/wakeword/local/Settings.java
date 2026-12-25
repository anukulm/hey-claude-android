package app.wakeword.local;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Everything the user can configure, stored only on this phone. */
final class Settings {
    static final String CLAUDE = "com.anthropic.claude";
    static final String DEFAULT_PHRASES = "hey claude, hey clod";

    private Settings() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** Phrases as lower-case words, because the recognizer only knows plain words. */
    static List<String> phrases(Context c) {
        List<String> out = new ArrayList<>();
        for (String p : prefs(c).getString("phrases", DEFAULT_PHRASES).split(",")) {
            String clean = p.toLowerCase(Locale.US).replaceAll("[^a-z' ]", " ").trim().replaceAll("\\s+", " ");
            if (!clean.isEmpty() && !out.contains(clean)) out.add(clean);
        }
        if (out.isEmpty()) out.add("hey claude");
        return out;
    }

    static float minConfidence(Context c) { return prefs(c).getInt("confidence", 60) / 100f; }
    static boolean chargingOnly(Context c) { return prefs(c).getBoolean("charging", false); }
    static int fromHour(Context c) { return prefs(c).getInt("from", 0); }
    static int toHour(Context c) { return prefs(c).getInt("to", 24); }

    /** Buttons to press in order. "Menu name > Option name" means two presses; empty means automatic. */
    static List<String> buttonSteps(Context c) {
        List<String> steps = new ArrayList<>();
        for (String s : prefs(c).getString("button", "").split(">")) {
            if (!s.trim().isEmpty()) steps.add(s.trim());
        }
        return steps;
    }

    /** Hours may wrap past midnight, for example 20 to 7. */
    static boolean hourAllowed(int hour, int from, int to) {
        if (from == to) return true;
        return from < to ? hour >= from && hour < to : hour >= from || hour < to;
    }

    static void status(Context c, String text) { prefs(c).edit().putString("status", text).apply(); }
}

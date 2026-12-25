package app.wakeword.local;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Learns and checks the owner's voice. Only the numbers describing the voice are stored, never audio.
 * This filters out other people; it is not a security lock, and a recording could fool it.
 */
final class VoicePrint {
    static final int SAMPLES = 6;

    private VoicePrint() { }

    static boolean trained(Context c) { return Settings.prefs(c).contains("voiceprint"); }
    static boolean training(Context c) { return Settings.prefs(c).getBoolean("training", false); }
    static boolean required(Context c) { return Settings.prefs(c).getBoolean("onlyMe", true); }

    static void startTraining(Context c) {
        Settings.prefs(c).edit().putBoolean("training", true).putString("samples", "[]").apply();
    }

    static void cancelTraining(Context c) {
        Settings.prefs(c).edit().putBoolean("training", false).remove("samples").apply();
    }

    /** The voice vector for an utterance, scaled to length 1, or null if there was too little speech. */
    static double[] vector(String resultJson) throws JSONException {
        JSONArray raw = new JSONObject(resultJson).optJSONArray("spk");
        return raw == null ? null : unit(toArray(raw));
    }

    /** Adds one training sample and returns the message to show. */
    static String addSample(Context c, double[] sample) throws JSONException {
        SharedPreferences p = Settings.prefs(c);
        JSONArray saved = new JSONArray(p.getString("samples", "[]"));
        saved.put(toJson(sample));
        if (saved.length() < SAMPLES) {
            p.edit().putString("samples", saved.toString()).apply();
            return "Got " + saved.length() + " of " + SAMPLES + ". Say it again.";
        }
        List<double[]> all = new ArrayList<>();
        for (int i = 0; i < saved.length(); i++) all.add(toArray(saved.getJSONArray(i)));
        // How closely each sample matches the others shows how much this voice naturally varies.
        double lowest = 1;
        for (int i = 0; i < all.size(); i++) {
            List<double[]> rest = new ArrayList<>(all);
            double[] one = rest.remove(i);
            lowest = Math.min(lowest, similarity(one, average(rest)));
        }
        int cutoff = (int) Math.round(100 * Math.max(0.30, Math.min(0.85, lowest - 0.08)));
        p.edit().putString("voiceprint", toJson(average(all)).toString())
            .putInt("similarity", cutoff).putBoolean("training", false).remove("samples").apply();
        return "Voice learned. Match needed: " + cutoff + "%.";
    }

    static double score(Context c, double[] sample) throws JSONException {
        return similarity(sample, toArray(new JSONArray(Settings.prefs(c).getString("voiceprint", "[]"))));
    }

    static double similarity(double[] a, double[] b) {
        if (a.length != b.length) return 0;
        double dot = 0;
        for (int i = 0; i < a.length; i++) dot += a[i] * b[i];
        return dot;
    }

    private static double[] average(List<double[]> vectors) {
        double[] sum = new double[vectors.get(0).length];
        for (double[] v : vectors) for (int i = 0; i < sum.length; i++) sum[i] += v[i];
        return unit(sum);
    }

    private static double[] unit(double[] v) {
        double length = 0;
        for (double x : v) length += x * x;
        length = Math.sqrt(length);
        if (length == 0) return v;
        for (int i = 0; i < v.length; i++) v[i] /= length;
        return v;
    }

    private static double[] toArray(JSONArray json) throws JSONException {
        double[] v = new double[json.length()];
        for (int i = 0; i < v.length; i++) v[i] = json.getDouble(i);
        return v;
    }

    private static JSONArray toJson(double[] v) throws JSONException {
        JSONArray json = new JSONArray();
        for (double x : v) json.put(x);
        return json;
    }
}

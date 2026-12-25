package app.wakeword.local;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import java.util.Calendar;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.SpeakerModel;
import org.vosk.android.StorageService;

/** Listens for the wake phrase on the phone itself. Audio stays in memory and is discarded. */
public class WakeService extends Service {
    static final String STOP = "stop";
    static final String RELOAD = "reload";
    private static final int RATE = 16000;
    private static final int SOURCE_HOTWORD = 1999; // the phone's own assistant, not a real conflict
    private static final String[] DECOYS = {
        "hey cloud", "hey close", "close", "hey there", "hey", "hey google", "okay", "the cloud", "cloud", "claude", "[unk]"
    };

    private volatile boolean running;
    private volatile boolean reload;
    private Thread worker;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            Settings.status(this, "Stopped.");
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(1, notification());
            }
        } catch (RuntimeException e) {
            Settings.status(this, "Android refused to start listening: " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        reload = true;
        if (worker == null) {
            running = true;
            worker = new Thread(this::run, "wake-word");
            worker.start();
        }
        // Android does not let an app reopen the microphone from the background, so no auto-restart.
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(
            new NotificationChannel("listening", "Listening", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
            new Intent(this, WakeService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "listening")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Wake word is on")
            .setContentText("Listening on this phone only")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
            .build();
    }

    private void run() {
        Settings.status(this, "Loading the speech model...");
        PowerManager.WakeLock lock = getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wakeword:listening");
        try (Model model = new Model(StorageService.sync(this, "model", "model"));
             SpeakerModel voices = new SpeakerModel(StorageService.sync(this, "spk", "spk"))) {
            while (running) {
                String wait = reasonToWait();
                if (wait != null) {
                    Settings.status(this, wait);
                    pause(5000);
                    continue;
                }
                boolean heard;
                lock.acquire();
                try { heard = listen(model, voices); } finally { lock.release(); }
                if (heard && running) {
                    VoiceButtonService.wake(this);
                    pause(12000); // lets Claude take the microphone before we look at it again
                } else {
                    pause(500);
                }
            }
        } catch (Exception | UnsatisfiedLinkError e) {
            if (running) Settings.status(this, "Stopped by an error: " + e);
        } finally {
            stopSelf();
        }
    }

    private void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { /* running is checked by the caller */ }
    }

    private String reasonToWait() {
        String schedule = scheduleReason();
        if (schedule != null) return schedule;
        if (microphoneUsers() > 0) return "Paused: another app is using the microphone.";
        return null;
    }

    private String scheduleReason() {
        if (VoicePrint.training(this)) return null; // the owner is holding the phone
        if (Settings.chargingOnly(this) && !getSystemService(BatteryManager.class).isCharging()) {
            return "Paused: waiting for the charger.";
        }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (!Settings.hourAllowed(hour, Settings.fromHour(this), Settings.toHour(this))) {
            return "Paused: outside your listening hours.";
        }
        return null;
    }

    private int microphoneUsers() {
        int n = 0;
        AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        for (AudioRecordingConfiguration c : audio.getActiveRecordingConfigurations()) {
            if (c.getClientAudioSource() != SOURCE_HOTWORD) n++;
        }
        return n;
    }

    /** Returns true when the phrase is heard, false when listening should pause or reload. */
    @SuppressLint("MissingPermission")
    private boolean listen(Model model, SpeakerModel voices) throws Exception {
        reload = false;
        List<String> phrases = Settings.phrases(this);
        float minConfidence = Settings.minConfidence(this);
        JSONArray grammar = new JSONArray();
        for (String p : phrases) grammar.put(p);
        for (String d : DECOYS) if (!phrases.contains(d)) grammar.put(d);

        int size = Math.max(AudioRecord.getMinBufferSize(RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE);
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
        try (Recognizer recognizer = new Recognizer(model, RATE, grammar.toString())) {
            recognizer.setWords(true);
            recognizer.setSpeakerModel(voices);
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                Settings.status(this, "The microphone is not available yet.");
                return false;
            }
            Settings.status(this, VoicePrint.training(this)
                ? "Learning your voice. Say \"" + phrases.get(0) + "\" now, then pause."
                : "Listening for: " + String.join(", ", phrases));
            short[] buffer = new short[RATE / 5];
            long nextCheck = System.currentTimeMillis() + 2000;
            while (running && !reload) {
                int n = mic.read(buffer, 0, buffer.length);
                if (n < 0) return false;
                if (recognizer.acceptWaveForm(buffer, n)) {
                    String result = recognizer.getResult();
                    if (matches(result, phrases, minConfidence) && accept(result)) return true;
                }
                if (System.currentTimeMillis() > nextCheck) {
                    nextCheck = System.currentTimeMillis() + 2000;
                    // One microphone user is this app.
                    if (microphoneUsers() > 1 || scheduleReason() != null) return false;
                }
            }
            return false;
        } finally {
            mic.release();
        }
    }

    /** Decides what to do with a heard phrase: learn from it, ignore it, or act on it. */
    private boolean accept(String result) throws Exception {
        boolean training = VoicePrint.training(this);
        if (!training && !VoicePrint.required(this)) {
            Settings.status(this, "Heard it. Opening Claude...");
            return true;
        }
        if (!training && !VoicePrint.trained(this)) {
            Settings.status(this, "Heard it, but your voice has not been learned yet.");
            return false;
        }
        double[] voice = VoicePrint.vector(result);
        if (voice == null) {
            Settings.status(this, "Too short to check the voice. Say it a little slower.");
            return false;
        }
        if (training) {
            Settings.status(this, VoicePrint.addSample(this, voice));
            return false;
        }
        long score = Math.round(100 * VoicePrint.score(this, voice));
        int needed = Settings.prefs(this).getInt("similarity", 60);
        boolean mine = score >= needed;
        Settings.status(this, (mine ? "Your voice (" : "Ignored a different voice (")
            + score + "% match, " + needed + "% needed).");
        return mine;
    }

    /** True if a phrase appears as consecutive words with enough average confidence. */
    static boolean matches(String json, List<String> phrases, float minConfidence) throws Exception {
        JSONArray words = new JSONObject(json).optJSONArray("result");
        if (words == null) return false;
        for (String phrase : phrases) {
            String[] want = phrase.split(" ");
            for (int i = 0; i + want.length <= words.length(); i++) {
                double total = 0;
                int k = 0;
                while (k < want.length && want[k].equals(words.getJSONObject(i + k).getString("word"))) {
                    total += words.getJSONObject(i + k).optDouble("conf", 0);
                    k++;
                }
                if (k == want.length && total / k >= minConfidence) return true;
            }
        }
        return false;
    }
}

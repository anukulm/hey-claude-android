package app.wakeword.local;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Opens Claude and presses its voice button. Idle except for a few seconds after the wake phrase. */
public class VoiceButtonService extends AccessibilityService {
    private static final long ARMED_MS = 25000;
    private static volatile VoiceButtonService instance;

    // Whole-label matches only, so chat text that mentions "voice" is never pressed.
    private static final Pattern START = Pattern.compile(
        "(?:(?:use|start|enter|open|begin|switch to) )?(?:a |an |the )?(?:new )?voice(?: mode| call| chat| conversation)?(?: with claude)?"
        + "|(?:start|begin|new) (?:a )?call(?: with claude)?"
        + "|(?:call|talk to|speak to|speak with) claude", Pattern.CASE_INSENSITIVE);
    private static final Pattern IN_CALL = Pattern.compile(
        "(?:end|leave|exit|stop|close) (?:the )?(?:call|voice(?: mode| call| chat)?)", Pattern.CASE_INSENSITIVE);

    /** Buttons that open a menu containing the voice option, rather than starting a call themselves. */
    private static final Pattern MENU = Pattern.compile(
        "voice (?:and|&) dictation|dictation (?:and|&) voice", Pattern.CASE_INSENSITIVE);
    private static final long MENU_MS = 8000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private long deadline;
    private boolean reportOnly;
    private int pressed;
    private String lastPressed;
    private final Set<String> seen = new LinkedHashSet<>();

    @Override protected void onServiceConnected() { instance = this; }
    @Override public boolean onUnbind(Intent intent) { instance = null; return super.onUnbind(intent); }
    @Override public void onDestroy() { instance = null; main.removeCallbacksAndMessages(null); super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { /* the screen is polled only while armed */ }
    @Override public void onInterrupt() { }

    static boolean isOn() { return instance != null; }

    static void wake(Context c) { begin(c, false); }

    /** Lists button labels instead of pressing anything, to find the right name. */
    static void report(Context c) { begin(c, true); }

    /** Called once the phone is unlocked. */
    static void unlocked() {
        VoiceButtonService s = instance;
        if (s != null) s.main.post(s::openClaude);
    }

    private static void begin(Context c, boolean report) {
        VoiceButtonService s = instance;
        if (s == null) {
            Settings.status(c, "Heard it, but step 2 (button access) is off.");
            return;
        }
        s.main.post(() -> {
            s.reportOnly = report;
            boolean locked = s.getSystemService(KeyguardManager.class).isKeyguardLocked();
            boolean screenOn = s.getSystemService(PowerManager.class).isInteractive();
            if (locked || !screenOn) {
                s.startActivity(new Intent(s, UnlockActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else {
                s.openClaude();
            }
        });
    }

    private void openClaude() {
        Intent open = getPackageManager().getLaunchIntentForPackage(Settings.CLAUDE);
        if (open == null) {
            Settings.status(this, "The Claude app is not installed on this phone.");
            return;
        }
        startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        seen.clear();
        pressed = 0;
        deadline = SystemClock.uptimeMillis() + (reportOnly ? 8000 : ARMED_MS);
        main.removeCallbacks(look);
        main.postDelayed(look, 700);
    }

    private final Runnable look = this::lookForButton;

    private void lookForButton() {
        Found found = new Found();
        // A menu can be a separate window on top of Claude, so look at each of Claude's windows.
        for (AccessibilityWindowInfo window : getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && Settings.CLAUDE.contentEquals(String.valueOf(root.getPackageName()))) {
                scan(root, found, 0);
                if (found.button != null) break; // windows come topmost first, so a menu wins over the page
            }
        }
        if (!reportOnly) {
            if (found.inCall) {
                Settings.status(this, pressed > 0 ? "Voice call started." : "Already in a voice call.");
                return;
            }
            if (found.button != null && found.button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                pressed++;
                lastPressed = found.label;
                int steps = Settings.buttonSteps(this).size();
                boolean last = steps > 1 ? pressed >= steps : isStart(found.label);
                if (last) {
                    Settings.status(this, "Pressed \"" + found.label + "\".");
                    return;
                }
                Settings.status(this, "Pressed \"" + found.label + "\". Looking for the voice option...");
                seen.clear(); // a failure report should list the menu, not the page before it
                deadline = SystemClock.uptimeMillis() + MENU_MS;
                main.postDelayed(look, 700);
                return;
            }
        }
        if (SystemClock.uptimeMillis() < deadline) {
            main.postDelayed(look, 500);
            return;
        }
        Settings.prefs(this).edit().putString("report", String.join("\n", seen)).apply();
        Settings.status(this, reportOnly ? "Button list ready."
            : pressed > 0 ? "Pressed \"" + lastPressed + "\", but found no voice option after it. See the list below."
            : "Claude opened, but no voice button was found.");
        seen.clear();
    }

    private static final class Found {
        boolean inCall;
        AccessibilityNodeInfo button;
        String label;
    }

    private void scan(AccessibilityNodeInfo node, Found found, int depth) {
        if (node == null || depth > 60) return;
        if (node.isVisibleToUser()) {
            checkLabel(node, node.getContentDescription(), found);
            checkLabel(node, node.getText(), found);
        }
        for (int i = 0; i < node.getChildCount(); i++) scan(node.getChild(i), found, depth + 1);
    }

    private void checkLabel(AccessibilityNodeInfo node, CharSequence raw, Found found) {
        if (raw == null || node.isEditable()) return;
        String label = raw.toString().trim();
        if (label.isEmpty() || label.length() > 80) return;
        // The label often sits on an icon inside the button that is actually clickable.
        AccessibilityNodeInfo target = node;
        for (int up = 0; up < 3 && target != null && !target.isClickable(); up++) target = target.getParent();
        if (target == null || !target.isClickable()) return;
        seen.add(label);
        if (IN_CALL.matcher(label).matches()) found.inCall = true;
        List<String> steps = Settings.buttonSteps(this);
        boolean match = pressed < steps.size() ? sameName(steps.get(pressed), label)
            : isStart(label) || (pressed == 0 && MENU.matcher(label).matches());
        // The message box is at the bottom, so the last match wins.
        if (match && target.isEnabled()) { found.button = target; found.label = label; }
    }

    /** A menu option can carry a description after its name, on a new line or after a comma. */
    private static String firstPart(String label) { return label.split("[\\n,]", 2)[0].trim(); }

    private static boolean isStart(String label) { return START.matcher(firstPart(label)).matches(); }

    private static boolean sameName(String wanted, String label) {
        return wanted.equalsIgnoreCase(label) || wanted.equalsIgnoreCase(firstPart(label));
    }
}

package app.wakeword.local;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Bundle;

/** Turns the screen on and asks Android to show its normal unlock prompt. It cannot bypass the lock. */
public class UnlockActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (!keyguard.isKeyguardLocked()) { proceed(); return; }
        keyguard.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
            @Override public void onDismissSucceeded() { proceed(); }
            @Override public void onDismissCancelled() { giveUp(); }
            @Override public void onDismissError() { giveUp(); }
        });
    }

    private void proceed() {
        VoiceButtonService.unlocked();
        finish();
    }

    private void giveUp() {
        Settings.status(this, "Heard it, but the phone stayed locked.");
        finish();
    }
}

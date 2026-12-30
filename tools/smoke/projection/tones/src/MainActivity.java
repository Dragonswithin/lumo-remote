/** Shows which emulator app is selected. The service owns its single, time-limited playback track. */
package app.lumoremote.fixture.tone;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public final class MainActivity extends Activity {
    static boolean emulator() {
        return Build.VERSION.SDK_INT == 37 && ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!emulator()) {
            finish();
            return;
        }
        TextView title = new TextView(this);
        title.setText(getTitle() + "\n" + ToneService.TONE.frequency + " Hz");
        title.setTextSize(48);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(Color.WHITE);
        // Keep the app drawing so the test can prove its picture reached the receiver.
        title.post(new Runnable() {
            boolean light;
            @Override public void run() {
                if (!title.isAttachedToWindow()) return;
                light = !light;
                title.setBackgroundColor(light ? Color.LTGRAY : ToneService.TONE.color);
                title.postDelayed(this, 250);
            }
        });
        setContentView(title);
        playback(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        playback(intent);
    }

    private void playback(Intent intent) {
        if (!emulator()) return;
        Intent service = new Intent(this, ToneService.class);
        if (ToneService.TONE == ToneService.Tone.A) {
            String command = intent.getStringExtra("playback");
            if (command != null) {
                if (!command.equals("play") && !command.equals("pause") && !command.equals("silent")) return;
                service.putExtra("playback", command);
            }
        }
        startForegroundService(service);
    }
}

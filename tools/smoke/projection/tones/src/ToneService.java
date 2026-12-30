/**
 * Plays one bounded synthetic track per emulator app. The worker reports only the selected test
 * signal and playback head progress. Tone A remembers whether to play on picker re-entry.
 * No samples are stored. Setup failures report no progress.
 */
package app.lumoremote.fixture.tone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class ToneService extends Service {
    enum Tone {
        A(440, AudioAttributes.USAGE_MEDIA, 0xff095969),
        B(1000, AudioAttributes.USAGE_GAME, 0xff713065),
        C(1600, AudioAttributes.USAGE_NOTIFICATION, 0xff804011),
        D(2100, AudioAttributes.USAGE_MEDIA, 0xff26417d);

        final int frequency;
        final int usage;
        final int color;

        Tone(int frequency, int usage, int color) {
            this.frequency = frequency;
            this.usage = usage;
            this.color = color;
        }
    }

    // The build selects one variant for each separately installed app.
    static final Tone TONE = Tone.A;
    private static final String TAG = "LumoToneTest";
    private static final int RATE = 48_000;
    private static final String CHANNEL = "tone";
    private final LinkedBlockingQueue<String> commands = new LinkedBlockingQueue<>();
    private final Thread player = new Thread(this::play, "fixture-tone");

    @Override
    public void onCreate() {
        super.onCreate();
        if (!MainActivity.emulator()) {
            stopSelf();
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        Notification note = new Notification.Builder(this, CHANNEL)
                .setContentTitle(getApplicationInfo().loadLabel(getPackageManager()))
                .setContentText(TONE.frequency + " Hz")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .build();
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        player.start();
    }

    private AudioTrack createTrack(int sampleCount) {
        // Use raw tracks without requesting audio focus, so C cannot duck B. The service notification
        // is silent and independent of C's synthetic notification sound.
        return new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(TONE.usage)
                        .setContentType(TONE == Tone.C ? AudioAttributes.CONTENT_TYPE_SONIFICATION
                                : AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setAllowedCapturePolicy(TONE == Tone.D ? AudioAttributes.ALLOW_CAPTURE_BY_NONE
                                : AudioAttributes.ALLOW_CAPTURE_BY_ALL)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setSampleRate(RATE)
                        .build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(sampleCount * Short.BYTES)
                .build();
    }

    private void progress(int frames) {
        Log.i(TAG, "stage=playhead tone=" + TONE + " frequency=" + TONE.frequency
                + " advanced=" + (frames > 0) + " frames=" + frames);
    }

    private AudioTrack prepare() {
        // A tenth of a second contains an exact number of cycles for every signal.
        int frames = RATE / 10;
        short[] samples = new short[frames * 2];
        double peak = Short.MAX_VALUE * Math.pow(10, -18.0 / 20);
        for (int i = 0; i < frames; i++) {
            short value = (short) Math.round(peak * Math.sin(2 * Math.PI * TONE.frequency * i / RATE));
            samples[2 * i] = samples[2 * i + 1] = value;
        }
        AudioTrack track = createTrack(samples.length);
        try {
            if (track.write(samples, 0, samples.length) != samples.length ||
                    track.setLoopPoints(0, frames, -1) != AudioTrack.SUCCESS) {
                throw new IllegalStateException("Could not loop fixture tone");
            }
            return track;
        } catch (RuntimeException failure) {
            track.release();
            throw failure;
        }
    }

    private void play() {
        AudioTrack track = null;
        try {
            SharedPreferences settings = getSharedPreferences("tone", MODE_PRIVATE);
            boolean playing = TONE != Tone.A || settings.getBoolean("playing", true);
            long now = SystemClock.elapsedRealtime();
            long deadline = now + (TONE == Tone.A ? 180_000 : 120_000);
            long reportAt = now + 1000;
            int previous = 0;
            while (now < deadline) {
                String command = commands.poll(Math.min(reportAt, deadline) - now, TimeUnit.MILLISECONDS);
                if (command != null) {
                    // The system picker can launch the selected activity again with no extras.
                    if (!command.isEmpty()) {
                        playing = command.equals("play");
                        settings.edit().putBoolean("playing", playing).apply();
                    }
                    if (playing && track == null) track = prepare();
                    if (track != null && playing != (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING)) {
                        if (playing) track.play();
                        else track.pause();
                        previous = track.getPlaybackHeadPosition();
                    }
                }
                now = SystemClock.elapsedRealtime();
                if (now >= reportAt) {
                    int current = track == null ? 0 : track.getPlaybackHeadPosition();
                    boolean active = track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING;
                    progress(active ? current - previous : 0);
                    previous = current;
                    reportAt = now + 1000;
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            progress(0);
        } finally {
            if (track != null) track.release();
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!MainActivity.emulator() || intent == null) return START_NOT_STICKY;
        String command = intent.getStringExtra("playback");
        commands.offer(command == null ? "" : command);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        player.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

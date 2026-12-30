/**
 * Plays one bounded synthetic track per emulator app. The worker reports only the selected test
 * signal and playback head progress. No samples are stored. Setup failures report no progress.
 */
package app.lumoremote.fixture.tone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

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
    private final Thread player = new Thread(this::play, "fixture-tone");

    @Override
    public void onCreate() {
        super.onCreate();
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

    private void play() {
        // A tenth of a second contains an exact number of cycles for every signal.
        int frames = RATE / 10;
        short[] samples = new short[frames * 2];
        double peak = Short.MAX_VALUE * Math.pow(10, -18.0 / 20);
        for (int i = 0; i < frames; i++) {
            short value = (short) Math.round(peak * Math.sin(2 * Math.PI * TONE.frequency * i / RATE));
            samples[2 * i] = samples[2 * i + 1] = value;
        }
        AudioTrack track = null;
        try {
            track = createTrack(samples.length);
            if (track.write(samples, 0, samples.length) != samples.length ||
                    track.setLoopPoints(0, frames, -1) != AudioTrack.SUCCESS) {
                throw new IllegalStateException("Could not loop fixture tone");
            }
            track.play();
            long deadline = SystemClock.elapsedRealtime() + 120_000;
            int previous = track.getPlaybackHeadPosition();
            while (SystemClock.elapsedRealtime() + 1000 <= deadline) {
                Thread.sleep(1000);
                int current = track.getPlaybackHeadPosition();
                progress(track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING ? current - previous : 0);
                previous = current;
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

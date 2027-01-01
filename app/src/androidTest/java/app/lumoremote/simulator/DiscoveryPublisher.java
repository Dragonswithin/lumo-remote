/**
 * Advertises the reachable desktop fixtures on the emulator LAN. Each device has its own
 * asynchronous registration, and every state change runs on the main thread: Android 13 and
 * newer call back there directly, and earlier versions are forwarded to it. The service saves
 * nothing. A failed registration stops the publisher, and stopping it releases all registrations.
 */
package app.lumoremote.simulator;

import android.app.Service;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;

public final class DiscoveryPublisher extends Service {
    private NsdManager manager;
    private final Advertisement tv = new Advertisement("Test Display", "_viziocast._tcp", 7345, "mdl", "Test Display");
    private final Advertisement bar = new Advertisement("Test Soundbar", "_googlecast._tcp", 8009, "md", "Test Soundbar");
    private final Advertisement nativeBar = new Advertisement("Test Soundbar", "_viziocast._tcp", 9000, "dt", "2");
    private final Advertisement smartView =
        new Advertisement("Test Living Room", "_samsungmsf._tcp", 8001, "name", "Test Living Room");
    private final Advertisement airPlay =
        new Advertisement("Test Living Room", "_airplay._tcp", 7000, "manufacturer", "Samsung");
    private final Advertisement speaker =
        new Advertisement("Unrelated Speaker", "_airplay._tcp", 7001, "manufacturer", "Other");

    @Override public void onCreate() {
        super.onCreate();
        manager = getSystemService(NsdManager.class);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || !("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE))) {
            stopSelf();
        } else {
            tv.show(intent.getBooleanExtra("tv", false));
            bar.show(intent.getBooleanExtra("bar", false));
            nativeBar.show(intent.getBooleanExtra("nativeBar", false));
            boolean samsung = intent.getBooleanExtra("samsung", false);
            smartView.show(samsung);
            airPlay.show(samsung);
            speaker.show(samsung);
        }
        return START_NOT_STICKY;
    }

    private final class Advertisement implements NsdManager.RegistrationListener {
        private final NsdServiceInfo info = new NsdServiceInfo();
        private boolean wanted;
        private boolean registered;
        private boolean pending;

        Advertisement(String name, String type, int port, String attribute, String value) {
            info.setServiceName(name);
            info.setServiceType(type);
            info.setPort(port);
            info.setAttribute(attribute, value);
        }

        void show(boolean visible) {
            wanted = visible;
            if (pending || wanted == registered) return;
            pending = true;
            if (!wanted) manager.unregisterService(this);
            else if (Build.VERSION.SDK_INT >= 33) {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, getMainExecutor(), this);
            } else manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, this);
        }

        private void completed(boolean visible) {
            registered = visible;
            pending = false;
            show(wanted);
        }

        // Before Android 13 these arrive on NsdManager's own thread.
        private void onMain(Runnable step) {
            if (Build.VERSION.SDK_INT >= 33) step.run();
            else getMainExecutor().execute(step);
        }

        @Override public void onServiceRegistered(NsdServiceInfo result) { onMain(() -> completed(true)); }
        @Override public void onServiceUnregistered(NsdServiceInfo result) { onMain(() -> completed(false)); }
        @Override public void onUnregistrationFailed(NsdServiceInfo result, int code) { onMain(() -> stopSelf()); }
        @Override public void onRegistrationFailed(NsdServiceInfo result, int code) { onMain(() -> stopSelf()); }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        tv.show(false);
        bar.show(false);
        nativeBar.show(false);
        smartView.show(false);
        airPlay.show(false);
        speaker.show(false);
        super.onDestroy();
    }
}

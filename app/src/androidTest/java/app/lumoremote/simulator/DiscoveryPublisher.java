/**
 * Advertises the reachable desktop fixtures on the emulator LAN. Each device has its own
 * asynchronous registration on the main thread. The service saves nothing. A failed registration
 * stops the publisher, and stopping it releases both registrations.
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
    private final Advertisement tv = new Advertisement("Test Display", "_viziocast._tcp", 7345, "mdl");
    private final Advertisement bar = new Advertisement("Test Soundbar", "_googlecast._tcp", 9000, "md");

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
        }
        return START_NOT_STICKY;
    }

    private final class Advertisement implements NsdManager.RegistrationListener {
        private final NsdServiceInfo info = new NsdServiceInfo();
        private boolean wanted;
        private boolean registered;
        private boolean pending;

        Advertisement(String name, String type, int port, String attribute) {
            info.setServiceName(name);
            info.setServiceType(type);
            info.setPort(port);
            info.setAttribute(attribute, name);
        }

        @android.annotation.TargetApi(34) // The desktop launcher requires an API 34+ AVD.
        void show(boolean visible) {
            wanted = visible;
            if (pending || wanted == registered) return;
            pending = true;
            if (wanted) manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, getMainExecutor(), this);
            else manager.unregisterService(this);
        }

        private void completed(boolean visible) {
            registered = visible;
            pending = false;
            show(wanted);
        }

        @Override public void onServiceRegistered(NsdServiceInfo result) { completed(true); }
        @Override public void onServiceUnregistered(NsdServiceInfo result) { completed(false); }
        @Override public void onUnregistrationFailed(NsdServiceInfo result, int code) { stopSelf(); }
        @Override public void onRegistrationFailed(NsdServiceInfo result, int code) { stopSelf(); }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        tv.show(false);
        bar.show(false);
        super.onDestroy();
    }
}

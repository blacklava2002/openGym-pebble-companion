package ch.duartesantos.opengym;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * PebbleKit 2's listener (AndroidManifest.xml): the Pebble phone app binds it when openGym
 * Companion opens on the watch, and brings the watch's messages through it, openGym running or
 * not. Every call is checked against the pinned Pebble app (PebbleLink, PebbleTrust).
 */
public class PebbleListenerService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return PebbleLink.get(this).listener();
    }
}

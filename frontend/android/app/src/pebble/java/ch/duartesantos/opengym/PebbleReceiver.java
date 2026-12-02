package ch.duartesantos.opengym;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * The Pebble phone app's broadcasts while openGym is not running (AndroidManifest.xml): a message
 * from the Pebble watch app, or the answer to a screen sent to it. Passed to the link, which starts
 * the brain from what it saved (PebbleLink, docs/PEBBLE.md). While openGym runs, the link's own
 * receiver sees the same broadcast; the link handles each once.
 */
public class PebbleReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PebbleLink.get(context).onIntent(intent);
    }
}

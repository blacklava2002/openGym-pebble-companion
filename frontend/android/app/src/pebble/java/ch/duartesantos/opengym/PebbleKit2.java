package ch.duartesantos.opengym;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import java.util.HashMap;
import java.util.Map;

/**
 * PebbleKit Android 2's two binder interfaces, written out (docs/PEBBLE.md): the same calls its
 * AIDL makes (io.rebble.pebblekit2, Apache-2.0), so the app needs no Kotlin library.
 *
 *   UniversalRequestResponse.request(in Bundle data, SendDataCallback callback)
 *   SendDataCallback.onResult(in Bundle bundle)
 *
 * Each side offers the first: the Pebble phone app to send to the watch, openGym
 * (PebbleListenerService) to hear from it. The answer comes back through the second.
 */
final class PebbleKit2 {
    private PebbleKit2() {}

    private static final int CALL = IBinder.FIRST_CALL_TRANSACTION;

    /* ---------- the AppMessage dictionary as a Bundle ("<key>_TYPE", "<key>_VALUE") ---------- */

    static Bundle toBundle(Map<Integer, Object> dict) {
        Bundle b = new Bundle();
        for (Map.Entry<Integer, Object> e : dict.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = e.getValue();
            if (v instanceof Integer) {
                b.putString(k + "_TYPE", "Int32");
                b.putLong(k + "_VALUE", (Integer) v);
            } else if (v instanceof String) {
                b.putString(k + "_TYPE", "String");
                b.putString(k + "_VALUE", (String) v);
            }
        }
        return b;
    }

    /** The watch's dictionary: key numbers to Long (every integer type) or String. Bytes are left out. */
    static Map<Integer, Object> fromBundle(Bundle b) {
        Map<Integer, Object> out = new HashMap<>();
        if (b == null) return out;
        for (String typeKey : b.keySet()) {
            if (!typeKey.endsWith("_TYPE")) continue;
            String k = typeKey.substring(0, typeKey.length() - 5);
            long n;
            try { n = Long.parseLong(k); } catch (NumberFormatException e) { continue; }
            if (n < 0 || n > Integer.MAX_VALUE) continue;
            String type = b.getString(typeKey);
            String valueKey = k + "_VALUE";
            if ("String".equals(type)) {
                String s = b.getString(valueKey);
                if (s != null) out.put((int) n, s);
            } else if (type != null && type.matches("U?Int(8|16|32)")) {
                out.put((int) n, b.getLong(valueKey));
            }
        }
        return out;
    }

    /** A receive result: what openGym answers a message from the watch with. */
    static Bundle received(boolean ok) {
        Bundle r = new Bundle();
        r.putString(PebbleWire.KEY_TYPE, ok ? PebbleWire.RESULT_ACK : PebbleWire.RESULT_NACK);
        Bundle out = new Bundle();
        out.putBundle(PebbleWire.KEY_RESULTS, r);
        return out;
    }

    /* ---------- openGym's end: the binder PebbleListenerService returns ---------- */

    /** Where the answer to one call goes (the caller's SendDataCallback). Once. */
    static final class Reply {
        private IBinder callback;
        Reply(IBinder callback) { this.callback = callback; }

        synchronized void send(Bundle result) {
            IBinder cb = callback;
            callback = null;
            if (cb == null) return;
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(PebbleWire.BINDER_CALLBACK);
                d.writeInt(1);
                (result == null ? new Bundle() : result).writeToParcel(d, 0);
                cb.transact(CALL, d, r, 0);
                r.readException();
            } catch (Exception ignored) {
                // The Pebble app went away: nothing to answer.
            } finally {
                r.recycle();
                d.recycle();
            }
        }
    }

    /** The binder the Pebble phone app calls. The caller's uid comes with each call, from the system. */
    abstract static class Listener extends Binder {
        /** On a binder thread. Answer through the reply, now or later. */
        abstract void request(Bundle data, int callingUid, Reply reply);

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(PebbleWire.BINDER_REQUEST);
                return true;
            }
            if (code != CALL) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(PebbleWire.BINDER_REQUEST);
            Bundle in = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : new Bundle();
            IBinder cb = data.readStrongBinder();
            int uid = Binder.getCallingUid();
            reply.writeNoException();
            request(in, uid, new Reply(cb));
            return true;
        }
    }

    /* ---------- the Pebble app's end: one call to its service ---------- */

    interface Result {
        /** The Pebble app's answer, on a binder thread; null when it went away. */
        void onResult(Bundle answer);
    }

    /** Whether the call went out; the answer comes to the result. */
    static boolean call(IBinder service, Bundle request, Result result) {
        final boolean[] done = { false };
        Binder callback = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
                if (code == INTERFACE_TRANSACTION) {
                    reply.writeString(PebbleWire.BINDER_CALLBACK);
                    return true;
                }
                if (code != CALL) return super.onTransact(code, data, reply, flags);
                data.enforceInterface(PebbleWire.BINDER_CALLBACK);
                Bundle answer = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : new Bundle();
                reply.writeNoException();
                synchronized (done) { if (done[0]) return true; done[0] = true; }
                result.onResult(answer);
                return true;
            }
        };
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(PebbleWire.BINDER_REQUEST);
            d.writeInt(1);
            request.writeToParcel(d, 0);
            d.writeStrongBinder(callback);
            service.transact(CALL, d, r, 0);
            r.readException();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            r.recycle();
            d.recycle();
        }
    }
}

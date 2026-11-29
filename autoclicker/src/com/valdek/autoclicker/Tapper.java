package com.valdek.autoclicker;

import android.os.IBinder;
import android.os.Parcel;

/** App-side client for {@link TapService}. */
class Tapper {
    private final IBinder binder;

    Tapper(IBinder binder) { this.binder = binder; }

    boolean alive() { return binder.pingBinder(); }

    boolean start(int[] xy, int interval, int hold, int jitter, long limit, long durationMs) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(TapService.DESCRIPTOR);
            d.writeInt(xy.length / 2);
            for (int v : xy) d.writeInt(v);
            d.writeInt(interval); d.writeInt(hold); d.writeInt(jitter);
            d.writeLong(limit); d.writeLong(durationMs);
            binder.transact(TapService.START, d, r, 0);
            return r.readInt() == 1;
        } catch (Exception e) {
            return false;
        } finally { d.recycle(); r.recycle(); }
    }

    void stop() {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(TapService.DESCRIPTOR);
            binder.transact(TapService.STOP, d, r, 0);
        } catch (Exception ignored) {
        } finally { d.recycle(); r.recycle(); }
    }

    /** {count, running (0/1), canInject (0/1)}, or null if the service is gone. */
    long[] status() {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(TapService.DESCRIPTOR);
            binder.transact(TapService.STATUS, d, r, 0);
            return new long[] { r.readLong(), r.readInt(), r.readInt() };
        } catch (Exception e) {
            return null;
        } finally { d.recycle(); r.recycle(); }
    }
}

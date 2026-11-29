package com.valdek.autoclicker;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;
import java.util.Random;

/**
 * Runs inside Shizuku's process (shell privileges), started with Shizuku.bindUserService. It injects touch
 * events straight into the input system, which is far faster than running the `input tap` command.
 * The app talks to it over plain Binder transactions (see {@link Tapper} for the client side).
 */
public class TapService extends Binder {
    static final String DESCRIPTOR = "com.valdek.autoclicker.TapService";
    static final int START = 1, STOP = 2, STATUS = 3;
    static final int DESTROY = 16777114; // the code Shizuku sends when it removes a user service

    private final Object input;
    private final Method inject;
    private volatile Thread worker;
    private volatile long count;

    public TapService() {
        Object im = null;
        Method m = null;
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "input");
            im = Class.forName("android.hardware.input.IInputManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, b);
            m = im.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (Throwable t) {
            t.printStackTrace();
        }
        input = im;
        inject = m;
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        switch (code) {
            case START: {
                data.enforceInterface(DESCRIPTOR);
                int n = data.readInt();
                final int[] xy = new int[n * 2];
                for (int i = 0; i < n * 2; i++) xy[i] = data.readInt();
                final int interval = data.readInt(), hold = data.readInt(), jitter = data.readInt();
                final long limit = data.readLong(), durationMs = data.readLong();
                stopWorker();
                if (inject == null || n == 0) { if (reply != null) reply.writeInt(0); return true; }
                count = 0;
                Thread t = new Thread(() -> loop(xy, interval, hold, jitter, limit, durationMs), "taps");
                worker = t;
                t.start();
                if (reply != null) reply.writeInt(1);
                return true;
            }
            case STOP:
                data.enforceInterface(DESCRIPTOR);
                stopWorker();
                return true;
            case STATUS:
                data.enforceInterface(DESCRIPTOR);
                if (reply != null) {
                    reply.writeLong(count);
                    reply.writeInt(worker != null ? 1 : 0);
                    reply.writeInt(inject != null ? 1 : 0);
                }
                return true;
            case DESTROY:
                stopWorker();
                System.exit(0);
                return true;
            default:
                try { return super.onTransact(code, data, reply, flags); }
                catch (Exception e) { return false; }
        }
    }

    private void stopWorker() {
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
            try { t.join(500); } catch (InterruptedException ignored) { }
        }
    }

    private void loop(int[] xy, int interval, int hold, int jitter, long limit, long durationMs) {
        Random r = new Random();
        long end = durationMs > 0 ? SystemClock.uptimeMillis() + durationMs : Long.MAX_VALUE;
        int points = xy.length / 2, i = 0;
        Thread me = Thread.currentThread();
        try {
            while (worker == me && (limit <= 0 || count < limit) && SystemClock.uptimeMillis() < end) {
                float x = xy[2 * i], y = xy[2 * i + 1];
                if (jitter > 0) { x += r.nextInt(2 * jitter + 1) - jitter; y += r.nextInt(2 * jitter + 1) - jitter; }
                i = (i + 1) % points;
                long down = SystemClock.uptimeMillis();
                send(MotionEvent.ACTION_DOWN, down, down, x, y);
                if (hold > 0) Thread.sleep(hold);
                send(MotionEvent.ACTION_UP, down, SystemClock.uptimeMillis(), x, y);
                count++;
                if (interval > 0) Thread.sleep(interval);
                else if (Thread.interrupted()) break;
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable t) {
            t.printStackTrace();
        }
        if (worker == me) worker = null;
    }

    private void send(int action, long downTime, long time, float x, float y) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, time, action, Math.max(0, x), Math.max(0, y),
                1f, 1f, 0, 1f, 1f, 0, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inject.invoke(input, e, 0); // 0 = asynchronous: don't wait for the app to handle the tap
        e.recycle();
    }
}

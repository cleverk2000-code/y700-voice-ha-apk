package local.y700.sensevoice;

import android.os.Build;

/** Explicitly invoked by the shell-protected, leased mic diagnostic only. */
final class AAudioMicProbe {
    private AAudioMicProbe() {}
    static boolean supported() { return Build.VERSION.SDK_INT >= 34; }
    static void load() { System.loadLibrary("y700aaudioprobe"); }
    static native long open(int lowLatency,int device,int preset);
    static native long[] stats(long handle);
    static native void close(long handle);
}

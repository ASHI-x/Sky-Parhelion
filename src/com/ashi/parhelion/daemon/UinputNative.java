package com.ashi.parhelion.daemon;

/** JNI 入口：通过 /dev/uinput 注册真正的 Android input 设备。 */
final class UinputNative {
    static final String LIB_PATH = "/data/local/tmp/parhelion/libphkb.so";
    static volatile boolean loaded = false;
    static volatile String loadError = "";

    static {
        try {
            System.load(LIB_PATH);
            loaded = true;
        } catch (Throwable t) {
            loadError = String.valueOf(t);
            Log.i("uinput: load failed: " + t);
        }
    }

    private UinputNative() {
    }

    static native int nativeOpen(String path, String name, int vendor, int product);

    static native boolean nativeTap(int fd, int linuxKey, int holdMs);

    static native void nativeDestroy(int fd);
}

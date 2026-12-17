package com.veqxoo.liteforge;

public final class NativeEngine {
    static {
        System.loadLibrary("liteforge");
    }

    private NativeEngine() {}

    public static native int start(int workers, int target, int otpSeconds, String password);

    public static native void stop();

    public static native String stats();

    public static native void laneEvent(int lane, int type, String data);

    public static native void shutdown();
}

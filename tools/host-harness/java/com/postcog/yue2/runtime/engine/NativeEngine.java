package com.postcog.yue2.runtime.engine;
public class NativeEngine {
    public interface LineListener { void onLine(byte[] line); }
    static native String nativeGenerate(String req, String model, String vae, String outBase, int maxSeq, int cpuThreads, String device, int splitLayer, int endStartFrame, int endStopFrame, int outroStartFrame, String redrawJson, int outroFromFrame, int restFrames, LineListener l);
    static native void nativeCancel();
    static native void nativeRest(int percent);
    static native String nativeVersion();
}

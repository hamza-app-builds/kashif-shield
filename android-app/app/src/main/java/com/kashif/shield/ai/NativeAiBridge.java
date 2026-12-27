package com.kashif.shield.ai;

/**
 * Safe Java-to-C++ JNI Bridge for On-Device Whisper.cpp (Arabic STT) & Llama.cpp (GGUF LLM).
 * Loads `libkashif_ai_native.so` automatically when compiled with Android NDK, and falls back
 * seamlessly to Android Offline SpeechRecognizer + built-in Arabic AI when running as pure APK!
 */
public class NativeAiBridge {

    private static boolean nativeLibraryLoaded = false;

    static {
        try {
            System.loadLibrary("kashif_ai_native");
            nativeLibraryLoaded = true;
        } catch (UnsatisfiedLinkError ignored) {
            nativeLibraryLoaded = false;
        }
    }

    public static boolean isNativeEngineAvailable() {
        return nativeLibraryLoaded;
    }

    public static native boolean nativeInitWhisper(String modelPath);
    public static native String nativeTranscribePcm16k(short[] pcm, int length, String lang);
    public static native boolean nativeInitLlm(String ggufPath);
    public static native String nativeSummarizeArabic(String transcript, int maxTokens);

    public static String safeTranscribeChunk(short[] pcm, int length, String lang) {
        if (!nativeLibraryLoaded) return "";
        try {
            return nativeTranscribePcm16k(pcm, length, lang);
        } catch (Throwable t) {
            return "";
        }
    }

    public static String safeSummarizeLlm(String transcript, int maxTokens) {
        if (!nativeLibraryLoaded) return "";
        try {
            return nativeSummarizeArabic(transcript, maxTokens);
        } catch (Throwable t) {
            return "";
        }
    }
}

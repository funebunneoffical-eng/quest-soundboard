package com.funebunne.questsoundboard;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

final class NativeMicBridge {
    private static final long MAX_PCM_BYTES = 8L * 1024 * 1024;
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private NativeMicBridge() {
    }

    static void start(Context context) {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            System.loadLibrary("questmic");
            int hooks = nativeInit();
            if (hooks == 0) {
                XposedBridge.log("Quest Soundboard: native AAudio hooks were not installed.");
                return;
            }
            XposedBridge.log("Quest Soundboard: native AAudio hooks active (mask " + hooks + ").");
            Thread worker = new Thread(() -> poll(context.getApplicationContext()), "QuestSoundboardNative");
            worker.setDaemon(true);
            worker.start();
        } catch (UnsatisfiedLinkError | RuntimeException exception) {
            XposedBridge.log("Quest Soundboard: native AAudio support unavailable: " + exception);
        }
    }

    private static void poll(Context context) {
        long generation = Long.MIN_VALUE;
        boolean active = false;
        while (!Thread.currentThread().isInterrupted()) {
            boolean nextActive = false;
            long nextGeneration = Long.MIN_VALUE;
            Bundle state = null;
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                try {
                    state = context.getContentResolver()
                            .call(PcmProvider.STATE_URI, "state", null, null);
                } catch (RuntimeException exception) {
                    XposedBridge.log("Quest Soundboard: native hook could not read playback state: " + exception);
                }
            }
            if (state != null) {
                nextActive = state.getBoolean(PcmProvider.ACTIVE_KEY, false);
                nextGeneration = state.getLong(PcmProvider.GENERATION_KEY, Long.MIN_VALUE);
            }

            if (!nextActive) {
                if (active) {
                    nativeStop();
                }
                active = false;
                generation = nextGeneration;
            } else if (nextGeneration != generation) {
                byte[] pcm = readPcm(context);
                if (pcm != null) {
                    int rate = state.getInt(PcmProvider.RATE_KEY, 0);
                    int channels = state.getInt(PcmProvider.CHANNELS_KEY, 0);
                    nativeSetClip(pcm, rate, channels, nextGeneration);
                    generation = nextGeneration;
                    active = true;
                } else {
                    nativeStop();
                    generation = nextGeneration;
                    active = false;
                }
            }

            try {
                Thread.sleep(nextActive ? 250 : 1000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (active) {
            nativeStop();
        }
    }

    private static byte[] readPcm(Context context) {
        try (ParcelFileDescriptor descriptor = context.getContentResolver()
                .openFileDescriptor(PcmProvider.PCM_URI, "r")) {
            if (descriptor == null || descriptor.getStatSize() <= 0
                    || descriptor.getStatSize() > MAX_PCM_BYTES) {
                return null;
            }
            try (ParcelFileDescriptor.AutoCloseInputStream input =
                         new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_PCM_BYTES) {
                        return null;
                    }
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } catch (IOException | RuntimeException exception) {
            XposedBridge.log("Quest Soundboard: native hook could not read the selected clip: " + exception);
            return null;
        }
    }

    private static native int nativeInit();

    private static native void nativeSetClip(byte[] pcm, int sampleRate, int channels, long generation);

    private static native void nativeStop();
}

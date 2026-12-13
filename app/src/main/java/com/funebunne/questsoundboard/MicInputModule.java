package com.funebunne.questsoundboard;

import android.app.AndroidAppHelper;
import android.app.Application;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MicInputModule implements IXposedHookLoadPackage {
    private static final String OWN_PACKAGE = "com.funebunne.questsoundboard";
    private final Map<AudioRecord, PcmReader> readers = Collections.synchronizedMap(new WeakHashMap<>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam packageParam) {
        String packageName = packageParam.packageName;
        if (packageName == null || packageName.equals(OWN_PACKAGE)
                || packageName.equals("android") || packageName.startsWith("com.android.")) {
            return;
        }

        hookRead("read", new Class<?>[]{byte[].class, int.class, int.class}, ReadKind.BYTES);
        hookRead("read", new Class<?>[]{byte[].class, int.class, int.class, int.class}, ReadKind.BYTES);
        hookRead("read", new Class<?>[]{short[].class, int.class, int.class}, ReadKind.SHORTS);
        hookRead("read", new Class<?>[]{short[].class, int.class, int.class, int.class}, ReadKind.SHORTS);
        hookRead("read", new Class<?>[]{ByteBuffer.class, int.class}, ReadKind.BYTE_BUFFER);
        hookRelease();
        hookApplicationAttach();
    }

    private void hookApplicationAttach() {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    NativeMicBridge.start((Context) param.args[0]);
                }
            });
        } catch (NoSuchMethodError | XposedHelpers.ClassNotFoundError exception) {
            XposedBridge.log("Quest Soundboard: Application.attach unavailable; native capture hooks are disabled.");
        }
    }

    private void hookRead(String name, Class<?>[] signature, ReadKind kind) {
        Object[] arguments = new Object[signature.length + 1];
        System.arraycopy(signature, 0, arguments, 0, signature.length);
        arguments[signature.length] = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.getResult();
                if (!(result instanceof Integer) || (Integer) result <= 0) {
                    return;
                }
                AudioRecord record = (AudioRecord) param.thisObject;
                try {
                    PcmReader reader = readerFor(record);
                    if (reader == null) {
                        return;
                    }
                    int count = (Integer) result;
                    int channels = Math.max(1, record.getChannelCount());
                    int encoding = record.getAudioFormat();
                    if (kind == ReadKind.BYTES) {
                        byte[] output = (byte[]) param.args[0];
                        reader.fill(output, (Integer) param.args[1], count, channels, encoding);
                    } else if (kind == ReadKind.SHORTS) {
                        short[] output = (short[]) param.args[0];
                        reader.fill(output, (Integer) param.args[1], count, channels);
                    } else {
                        ByteBuffer output = (ByteBuffer) param.args[0];
                        int start = output.position() - count;
                        if (start >= 0) {
                            reader.fill(output, start, count, channels, encoding);
                        }
                    }
                } catch (RuntimeException exception) {
                    XposedBridge.log("Quest Soundboard mic hook skipped a read: " + exception);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(AudioRecord.class, name, arguments);
        } catch (NoSuchMethodError | XposedHelpers.ClassNotFoundError exception) {
            XposedBridge.log("Quest Soundboard: AudioRecord." + name + " overload unavailable.");
        }
    }

    private void hookRelease() {
        try {
            XposedHelpers.findAndHookMethod(AudioRecord.class, "release", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PcmReader reader;
                    synchronized (readers) {
                        reader = readers.remove((AudioRecord) param.thisObject);
                    }
                    if (reader != null) {
                        reader.close();
                    }
                }
            });
        } catch (NoSuchMethodError | XposedHelpers.ClassNotFoundError exception) {
            XposedBridge.log("Quest Soundboard: AudioRecord.release unavailable.");
        }
    }

    private PcmReader readerFor(AudioRecord record) {
        synchronized (readers) {
            PcmReader reader = readers.get(record);
            if (reader == null) {
                android.app.Application application = AndroidAppHelper.currentApplication();
                if (application == null) {
                    return null;
                }
                reader = new PcmReader(application, record.getSampleRate());
                readers.put(record, reader);
            }
            return reader;
        }
    }

    private enum ReadKind {
        BYTES,
        SHORTS,
        BYTE_BUFFER
    }

    private static final class PcmReader {
        private static final int CHUNK_FRAMES = 1024;
        private static final int MAX_QUEUED_FRAMES = CHUNK_FRAMES * 8;
        private static final long MAX_PCM_BYTES = 8L * 1024 * 1024;
        private static final int MAX_OUTPUT_FRAMES = 2_000_000;
        private final WeakReference<android.app.Application> application;
        private final int targetRate;
        private final ArrayDeque<float[]> queue = new ArrayDeque<>();
        private final AtomicBoolean running = new AtomicBoolean(true);
        private int queuedFrames;
        private float[] current;
        private int currentOffset;

        PcmReader(android.app.Application application, int targetRate) {
            this.application = new WeakReference<>(application);
            this.targetRate = targetRate;
            Thread worker = new Thread(this::run, "QuestSoundboardMic");
            worker.setDaemon(true);
            worker.start();
        }

        private void run() {
            long generation = Long.MIN_VALUE;
            float[] samples = null;
            int writeOffset = 0;
            long lastStateCheck = 0;
            boolean active = false;
            while (running.get()) {
                long now = System.currentTimeMillis();
                if (now - lastStateCheck >= 200) {
                    lastStateCheck = now;
                    Bundle state = readState();
                    boolean nextActive = state != null && state.getBoolean(PcmProvider.ACTIVE_KEY, false);
                    long nextGeneration = state == null ? Long.MIN_VALUE : state.getLong(PcmProvider.GENERATION_KEY, Long.MIN_VALUE);
                    if (!nextActive) {
                        active = false;
                        samples = null;
                        writeOffset = 0;
                        clearQueue();
                    } else if (nextGeneration != generation) {
                        clearQueue();
                        generation = nextGeneration;
                        active = loadClip();
                        samples = active ? decodeAndResample(state) : null;
                        writeOffset = 0;
                    }
                }

                if (active && samples != null && writeOffset < samples.length) {
                    float[] chunk;
                    synchronized (queue) {
                        if (queuedFrames >= MAX_QUEUED_FRAMES) {
                            chunk = null;
                        } else {
                            int length = Math.min(CHUNK_FRAMES, samples.length - writeOffset);
                            chunk = new float[length];
                            System.arraycopy(samples, writeOffset, chunk, 0, length);
                            queue.addLast(chunk);
                            queuedFrames += length;
                        }
                    }
                    if (chunk != null) {
                        writeOffset += chunk.length;
                    }
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        private Bundle readState() {
            android.app.Application app = application.get();
            if (app == null) {
                return null;
            }
            try {
                return app.getContentResolver().call(PcmProvider.STATE_URI, "state", null, null);
            } catch (RuntimeException exception) {
                XposedBridge.log("Quest Soundboard: could not read playback state: " + exception);
                return null;
            }
        }

        private boolean loadClip() {
            android.app.Application app = application.get();
            if (app == null) {
                return false;
            }
            try (ParcelFileDescriptor descriptor = app.getContentResolver()
                    .openFileDescriptor(PcmProvider.PCM_URI, "r")) {
                return descriptor != null && descriptor.getStatSize() > 0
                        && descriptor.getStatSize() <= MAX_PCM_BYTES;
            } catch (IOException | RuntimeException exception) {
                XposedBridge.log("Quest Soundboard: selected clip is unavailable: " + exception);
                return false;
            }
        }

        private float[] decodeAndResample(Bundle state) {
            android.app.Application app = application.get();
            if (app == null || targetRate < 8000 || targetRate > 192000) {
                return null;
            }
            int sourceRate = state.getInt(PcmProvider.RATE_KEY, 0);
            int sourceChannels = state.getInt(PcmProvider.CHANNELS_KEY, 0);
            if (sourceRate < 8000 || sourceRate > 192000 || sourceChannels < 1 || sourceChannels > 2) {
                return null;
            }

            try {
                ParcelFileDescriptor descriptor = app.getContentResolver()
                        .openFileDescriptor(PcmProvider.PCM_URI, "r");
                if (descriptor == null) {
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
                    byte[] pcm = output.toByteArray();
                    int bytesPerFrame = sourceChannels * 2;
                    int inputFrames = pcm.length / bytesPerFrame;
                    if (inputFrames == 0) {
                        return null;
                    }

                    float[] mono = new float[inputFrames];
                    for (int frame = 0; frame < inputFrames; frame++) {
                        int offset = frame * bytesPerFrame;
                        int left = (short) ((pcm[offset] & 0xff) | (pcm[offset + 1] << 8));
                        if (sourceChannels == 1) {
                            mono[frame] = left / 32768.0f;
                        } else {
                            int right = (short) ((pcm[offset + 2] & 0xff) | (pcm[offset + 3] << 8));
                            mono[frame] = (left + right) / 65536.0f;
                        }
                    }

                    int outputFrames = Math.max(1, (int) ((long) inputFrames * targetRate / sourceRate));
                    if (outputFrames > MAX_OUTPUT_FRAMES) {
                        XposedBridge.log("Quest Soundboard: selected clip is too long for the target capture rate.");
                        return null;
                    }
                    float[] resampled = new float[outputFrames];
                    for (int i = 0; i < outputFrames; i++) {
                        double position = (double) i * sourceRate / targetRate;
                        int first = Math.min((int) position, inputFrames - 1);
                        int second = Math.min(first + 1, inputFrames - 1);
                        float fraction = (float) (position - first);
                        resampled[i] = mono[first] + (mono[second] - mono[first]) * fraction;
                    }
                    return resampled;
                }
            } catch (IOException | RuntimeException exception) {
                XposedBridge.log("Quest Soundboard: could not read selected clip: " + exception);
                return null;
            }
        }

        private boolean fill(byte[] output, int offset, int byteCount, int channels, int encoding) {
            int bytesPerSample = encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
            if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                return false;
            }
            int frames = byteCount / (channels * bytesPerSample);
            synchronized (queue) {
                if (frames == 0 || queuedFrames < frames) {
                    return false;
                }
                for (int frame = 0; frame < frames; frame++) {
                    float sample = nextSample();
                    for (int channel = 0; channel < channels; channel++) {
                        int index = offset + (frame * channels + channel) * bytesPerSample;
                        if (bytesPerSample == 2) {
                            int value = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * 32767)));
                            output[index] = (byte) value;
                            output[index + 1] = (byte) (value >>> 8);
                        } else {
                            int bits = Float.floatToIntBits(sample);
                            output[index] = (byte) bits;
                            output[index + 1] = (byte) (bits >>> 8);
                            output[index + 2] = (byte) (bits >>> 16);
                            output[index + 3] = (byte) (bits >>> 24);
                        }
                    }
                }
                return true;
            }
        }

        private boolean fill(short[] output, int offset, int sampleCount, int channels) {
            int frames = sampleCount / channels;
            synchronized (queue) {
                if (frames == 0 || queuedFrames < frames) {
                    return false;
                }
                for (int frame = 0; frame < frames; frame++) {
                    short sample = (short) Math.max(Short.MIN_VALUE,
                            Math.min(Short.MAX_VALUE, Math.round(nextSample() * 32767)));
                    for (int channel = 0; channel < channels; channel++) {
                        output[offset + frame * channels + channel] = sample;
                    }
                }
                return true;
            }
        }

        private boolean fill(ByteBuffer output, int offset, int byteCount, int channels, int encoding) {
            int bytesPerSample = encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
            if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                return false;
            }
            int frames = byteCount / (channels * bytesPerSample);
            synchronized (queue) {
                if (frames == 0 || queuedFrames < frames) {
                    return false;
                }
                for (int frame = 0; frame < frames; frame++) {
                    float sample = nextSample();
                    for (int channel = 0; channel < channels; channel++) {
                        int index = offset + (frame * channels + channel) * bytesPerSample;
                        if (bytesPerSample == 2) {
                            int value = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * 32767)));
                            output.put(index, (byte) value);
                            output.put(index + 1, (byte) (value >>> 8));
                        } else {
                            int bits = Float.floatToIntBits(sample);
                            output.put(index, (byte) bits);
                            output.put(index + 1, (byte) (bits >>> 8));
                            output.put(index + 2, (byte) (bits >>> 16));
                            output.put(index + 3, (byte) (bits >>> 24));
                        }
                    }
                }
                return true;
            }
        }

        private float nextSample() {
            while (current == null || currentOffset >= current.length) {
                current = queue.pollFirst();
                currentOffset = 0;
            }
            queuedFrames--;
            return current[currentOffset++];
        }

        private void clearQueue() {
            synchronized (queue) {
                queue.clear();
                current = null;
                currentOffset = 0;
                queuedFrames = 0;
            }
        }

        void close() {
            running.set(false);
            clearQueue();
        }
    }
}

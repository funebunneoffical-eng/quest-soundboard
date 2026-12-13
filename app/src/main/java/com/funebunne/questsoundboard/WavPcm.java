package com.funebunne.questsoundboard;

import android.content.ContentResolver;
import android.net.Uri;

import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

final class WavPcm {
    private static final long MAX_PCM_BYTES = 8L * 1024 * 1024;

    private WavPcm() {
    }

    static Metadata extract(ContentResolver resolver, Uri source, File destination) throws IOException {
        File temporary = File.createTempFile("soundboard-", ".wav", destination.getParentFile());
        try {
            ParcelFileDescriptor descriptor = resolver.openFileDescriptor(source, "r");
            if (descriptor == null) {
                throw new IOException("Could not open the selected audio file.");
            }
            try (ParcelFileDescriptor.AutoCloseInputStream input =
                         new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                long total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_PCM_BYTES + 1024 * 1024) {
                        throw new IOException("WAV file is too large to send to the microphone.");
                    }
                    output.write(buffer, 0, count);
                }
            }

            try (RandomAccessFile wav = new RandomAccessFile(temporary, "r")) {
                if (!"RIFF".equals(readFourCc(wav)) || readUnsignedInt(wav) < 4 || !"WAVE".equals(readFourCc(wav))) {
                    throw new IOException("Select a PCM WAV file to send to the microphone.");
                }

                int encoding = 0;
                int channels = 0;
                int sampleRate = 0;
                int bitsPerSample = 0;
                long dataOffset = -1;
                long dataLength = -1;

                while (wav.getFilePointer() + 8 <= wav.length()) {
                    String chunk = readFourCc(wav);
                    long chunkLength = readUnsignedInt(wav);
                    long chunkStart = wav.getFilePointer();
                    if (chunkLength > wav.length() - chunkStart) {
                        throw new IOException("The WAV file has an invalid chunk length.");
                    }

                    if ("fmt ".equals(chunk) && chunkLength >= 16) {
                        encoding = readUnsignedShort(wav);
                        channels = readUnsignedShort(wav);
                        sampleRate = (int) readUnsignedInt(wav);
                        wav.skipBytes(6);
                        bitsPerSample = readUnsignedShort(wav);
                    } else if ("data".equals(chunk)) {
                        dataOffset = chunkStart;
                        dataLength = chunkLength;
                    }
                    wav.seek(chunkStart + chunkLength + (chunkLength & 1));
                }

                if (encoding != 1 || bitsPerSample != 16 || channels < 1 || channels > 2
                        || sampleRate < 8000 || sampleRate > 192000 || dataOffset < 0
                        || dataLength < channels * 2L || dataLength > MAX_PCM_BYTES) {
                    throw new IOException("Mic playback supports PCM 16-bit mono or stereo WAV files up to 8 MB.");
                }
                if (dataLength % (channels * 2L) != 0) {
                    throw new IOException("The WAV audio data is not aligned to complete samples.");
                }

                wav.seek(dataOffset);
                try (FileOutputStream output = new FileOutputStream(destination)) {
                    byte[] buffer = new byte[16 * 1024];
                    long remaining = dataLength;
                    while (remaining > 0) {
                        int count = wav.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (count < 0) {
                            throw new IOException("The WAV file ended before its audio data was complete.");
                        }
                        output.write(buffer, 0, count);
                        remaining -= count;
                    }
                }
                return new Metadata(sampleRate, channels);
            }
        } finally {
            if (!temporary.delete()) {
                temporary.deleteOnExit();
            }
        }
    }

    private static String readFourCc(RandomAccessFile file) throws IOException {
        byte[] bytes = new byte[4];
        file.readFully(bytes);
        return new String(bytes, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static int readUnsignedShort(RandomAccessFile file) throws IOException {
        return file.readUnsignedByte() | (file.readUnsignedByte() << 8);
    }

    private static long readUnsignedInt(RandomAccessFile file) throws IOException {
        return ((long) file.readUnsignedByte())
                | ((long) file.readUnsignedByte() << 8)
                | ((long) file.readUnsignedByte() << 16)
                | ((long) file.readUnsignedByte() << 24);
    }

    static final class Metadata {
        final int sampleRate;
        final int channels;

        Metadata(int sampleRate, int channels) {
            this.sampleRate = sampleRate;
            this.channels = channels;
        }
    }
}

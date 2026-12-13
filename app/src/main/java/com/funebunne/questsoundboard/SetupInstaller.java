package com.funebunne.questsoundboard;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class SetupInstaller {
    private static final String TAG = "QuestSoundboardSetup";
    private static final String RELEASE_URL =
            "https://github.com/LSPosed/LSPosed/releases/download/v1.9.2/"
                    + "LSPosed-v1.9.2-7024-zygisk-release.zip";
    private static final String RELEASE_SHA256 =
            "0ebc6bcb465d1c4b44b7220ab5f0252e6b4eb7fe43da74650476d2798bb29622";
    private static final int MAX_DOWNLOAD_BYTES = 5 * 1024 * 1024;
    private static final String STATUS_COMMAND =
            "if [ \"$(id -u)\" != 0 ]; then echo ROOT_DENIED; exit 0; fi; "
                    + "if ! command -v magisk >/dev/null 2>&1; then echo NO_MAGISK; exit 0; fi; "
                    + "zygisk=\"$(magisk --sqlite \"SELECT value FROM settings WHERE key='zygisk';\" "
                    + "2>/dev/null | tr -d '\\r\\n')\"; "
                    + "[ \"$zygisk\" = 1 ] && z=1 || z=0; "
                    + "[ -d /data/adb/modules/zygisk_lsposed ] && installed=1 || installed=0; "
                    + "[ -f /data/adb/modules/zygisk_lsposed/disable ] && disabled=1 || disabled=0; "
                    + "[ -d /data/adb/modules_update/zygisk_lsposed ] && pending=1 || pending=0; "
                    + "printf 'STATUS|%s|%s|%s|%s\\n' \"$z\" \"$installed\" \"$disabled\" \"$pending\"";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private SetupInstaller() {
    }

    static void checkAndInstall(Activity activity, Consumer<Result> callback) {
        Context appContext = activity.getApplicationContext();
        EXECUTOR.execute(() -> {
            Result result;
            try {
                result = checkAndInstall(appContext);
            } catch (IOException | InterruptedException | SecurityException exception) {
                if (exception instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                String message = exception.getMessage();
                result = Result.error(message == null ? "Setup could not be completed." : message);
            }
            Result completed = result;
            MAIN.post(() -> {
                if (!activity.isFinishing()) {
                    callback.accept(completed);
                }
            });
        });
    }

    static void reboot(Activity activity, Consumer<String> callback) {
        EXECUTOR.execute(() -> {
            String message;
            try {
                runRoot("reboot");
                message = "Reboot command sent.";
            } catch (IOException | InterruptedException | SecurityException exception) {
                if (exception instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                message = exception.getMessage() == null
                        ? "Could not reboot the headset." : exception.getMessage();
            }
            String completed = message;
            MAIN.post(() -> {
                if (!activity.isFinishing()) {
                    callback.accept(completed);
                }
            });
        });
    }

    private static Result checkAndInstall(Context context) throws IOException, InterruptedException {
        SetupStatus status = parseStatus(runRoot(STATUS_COMMAND));
        if (status.rootDenied) {
            return Result.error("Root access was denied. Allow Quest Soundboard in Magisk, then try again.");
        }
        if (status.noMagisk) {
            return Result.error("Magisk was not found. This installer requires Magisk with Zygisk support.");
        }
        if (!status.zygisk) {
            return Result.needsMagisk(
                    "Enable Zygisk in Magisk > Settings, reboot, then run this check again.");
        }
        if (status.pending) {
            return Result.pending(
                    "LSPosed is staged for installation. Reboot, then check again to open LSPosed Manager.");
        }
        if (status.disabled) {
            return Result.needsMagisk(
                    "The LSPosed module is installed but disabled. Enable it in Magisk, then reboot.");
        }
        if (status.installed) {
            return Result.ready(
                    "LSPosed is installed. Open LSPosed Manager, enable Quest Soundboard, and select the apps to affect.");
        }

        File archive = new File(context.getCacheDir(), "lsposed-zygisk-v1.9.2.zip");
        try {
            downloadAndVerify(archive);
            runRoot("magisk --install-module " + shellQuote(archive.getAbsolutePath()));
        } finally {
            if (archive.exists() && !archive.delete()) {
                Log.w(TAG, "Could not remove the temporary LSPosed archive from app cache.");
            }
        }

        SetupStatus afterInstall = parseStatus(runRoot(STATUS_COMMAND));
        if (afterInstall.pending || afterInstall.installed) {
            return Result.pending("LSPosed was installed. Reboot the headset to finish setup.");
        }
        return Result.error("Magisk did not report an installed LSPosed module. Check the Magisk install log.");
    }

    private static SetupStatus parseStatus(String output) throws IOException {
        if (output.contains("ROOT_DENIED")) {
            return SetupStatus.rootDenied();
        }
        if (output.contains("NO_MAGISK")) {
            return SetupStatus.noMagisk();
        }
        int marker = output.lastIndexOf("STATUS|");
        if (marker < 0) {
            throw new IOException("Could not read the Magisk setup status: " + output);
        }
        String[] fields = output.substring(marker).trim().split("\\|");
        if (fields.length != 5) {
            throw new IOException("Magisk returned an unrecognized setup status.");
        }
        return new SetupStatus("1".equals(fields[1]), "1".equals(fields[2]),
                "1".equals(fields[3]), "1".equals(fields[4]), false, false);
    }

    private static void downloadAndVerify(File destination) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(RELEASE_URL).openConnection();
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(30_000);
        connection.setInstanceFollowRedirects(true);
        try {
            int responseCode = connection.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw new IOException("Could not download LSPosed (HTTP " + responseCode + ").");
            }
            long contentLength = connection.getContentLengthLong();
            if (contentLength <= 0 || contentLength > MAX_DOWNLOAD_BYTES) {
                throw new IOException("The LSPosed download has an unexpected size.");
            }

            MessageDigest digest = sha256();
            int total = 0;
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[16 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_DOWNLOAD_BYTES) {
                        throw new IOException("The LSPosed download exceeded the size limit.");
                    }
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
            }
            if (total != contentLength || !RELEASE_SHA256.equals(toHex(digest.digest()))) {
                throw new IOException("The downloaded LSPosed archive failed its integrity check.");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IOException("SHA-256 is unavailable on this device.", exception);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            output.append(Character.forDigit((value >>> 4) & 0x0f, 16));
            output.append(Character.forDigit(value & 0x0f, 16));
        }
        return output.toString();
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String runRoot(String command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        AtomicReference<IOException> readFailure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try (InputStream input = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() < 64 * 1024) {
                        output.write(buffer, 0, Math.min(count, 64 * 1024 - output.size()));
                    }
                }
            } catch (IOException exception) {
                readFailure.set(exception);
            }
        }, "QuestSoundboardRootOutput");
        reader.setDaemon(true);
        reader.start();

        try {
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                reader.join(5000);
                throw new IOException("The Magisk command timed out.");
            }
            reader.join(5000);
        } catch (InterruptedException exception) {
            process.destroyForcibly();
            throw exception;
        }
        if (reader.isAlive()) {
            throw new IOException("Could not finish reading the Magisk command output.");
        }
        if (readFailure.get() != null) {
            throw new IOException("Could not read the Magisk command output.", readFailure.get());
        }
        String result = output.toString("UTF-8").trim();
        if (process.exitValue() != 0) {
            throw new IOException(result.isEmpty()
                    ? "The Magisk command failed with exit code " + process.exitValue() + "."
                    : result);
        }
        return result;
    }

    static final class Result {
        final String message;
        final boolean showMagisk;
        final boolean showReboot;
        final boolean showManager;

        private Result(String message, boolean showMagisk, boolean showReboot, boolean showManager) {
            this.message = message;
            this.showMagisk = showMagisk;
            this.showReboot = showReboot;
            this.showManager = showManager;
        }

        static Result error(String message) {
            return new Result(message, false, false, false);
        }

        static Result needsMagisk(String message) {
            return new Result(message, true, false, false);
        }

        static Result pending(String message) {
            return new Result(message, false, true, false);
        }

        static Result ready(String message) {
            return new Result(message, false, false, true);
        }
    }

    private static final class SetupStatus {
        final boolean zygisk;
        final boolean installed;
        final boolean disabled;
        final boolean pending;
        final boolean rootDenied;
        final boolean noMagisk;

        SetupStatus(boolean zygisk, boolean installed, boolean disabled, boolean pending,
                    boolean rootDenied, boolean noMagisk) {
            this.zygisk = zygisk;
            this.installed = installed;
            this.disabled = disabled;
            this.pending = pending;
            this.rootDenied = rootDenied;
            this.noMagisk = noMagisk;
        }

        static SetupStatus rootDenied() {
            return new SetupStatus(false, false, false, false, true, false);
        }

        static SetupStatus noMagisk() {
            return new SetupStatus(false, false, false, false, false, true);
        }
    }
}

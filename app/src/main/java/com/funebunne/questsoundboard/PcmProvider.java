package com.funebunne.questsoundboard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.Manifest;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

public final class PcmProvider extends ContentProvider {
    static final Uri STATE_URI = Uri.parse("content://com.funebunne.questsoundboard.pcm/state");
    static final Uri PCM_URI = Uri.parse("content://com.funebunne.questsoundboard.pcm/current.pcm");
    static final String PREFS = "soundboard";
    static final String ACTIVE_KEY = "mic_active";
    static final String FILE_KEY = "mic_file";
    static final String CLIP_URI_KEY = "mic_clip_uri";
    static final String RATE_KEY = "mic_rate";
    static final String CHANNELS_KEY = "mic_channels";
    static final String GENERATION_KEY = "mic_generation";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!"state".equals(method)) {
            return super.call(method, arg, extras);
        }
        if (!callerHasMicrophonePermission()) {
            throw new SecurityException("Microphone permission is required to read the soundboard feed.");
        }
        SharedPreferences preferences = getContext().getSharedPreferences(PREFS, 0);
        Bundle state = new Bundle();
        state.putBoolean(ACTIVE_KEY, preferences.getBoolean(ACTIVE_KEY, false));
        state.putInt(RATE_KEY, preferences.getInt(RATE_KEY, 0));
        state.putInt(CHANNELS_KEY, preferences.getInt(CHANNELS_KEY, 0));
        state.putLong(GENERATION_KEY, preferences.getLong(GENERATION_KEY, 0));
        return state;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode) || !"current.pcm".equals(uri.getLastPathSegment())) {
            throw new FileNotFoundException("Only the active soundboard clip is available.");
        }
        if (!callerHasMicrophonePermission()) {
            throw new FileNotFoundException("Microphone permission is required to read the soundboard feed.");
        }
        SharedPreferences preferences = getContext().getSharedPreferences(PREFS, 0);
        if (!preferences.getBoolean(ACTIVE_KEY, false)) {
            throw new FileNotFoundException("Microphone playback is stopped.");
        }

        String path = preferences.getString(FILE_KEY, null);
        if (path == null) {
            throw new FileNotFoundException("No microphone clip is selected.");
        }
        File file = new File(path);
        try {
            String directory = getContext().getFilesDir().getCanonicalPath() + File.separator;
            if (!file.getCanonicalPath().startsWith(directory) || !file.isFile()) {
                throw new FileNotFoundException("The selected clip is unavailable.");
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (IOException exception) {
            throw new FileNotFoundException("Could not open the selected clip: " + exception.getMessage());
        }
    }

    @Override
    public String getType(Uri uri) {
        return "audio/L16";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        throw new UnsupportedOperationException("Query is not supported.");
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Insert is not supported.");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Delete is not supported.");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Update is not supported.");
    }

    private boolean callerHasMicrophonePermission() {
        int uid = Binder.getCallingUid();
        String[] packages = getContext().getPackageManager().getPackagesForUid(uid);
        if (packages == null) {
            return false;
        }
        for (String packageName : packages) {
            if (getContext().getPackageManager().checkPermission(Manifest.permission.RECORD_AUDIO, packageName)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        }
        return false;
    }
}

package com.funebunne.questsoundboard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.database.Cursor;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.File;
import java.util.ArrayList;

public final class MainActivity extends Activity {
    private static final int PICK_AUDIO = 1;
    private static final String PREFS = "soundboard";
    private static final String CLIPS_KEY = "clips";

    private final ArrayList<Clip> clips = new ArrayList<>();
    private LinearLayout clipList;
    private MediaPlayer player;
    private TextView micStatus;
    private TextView setupStatus;
    private Button setupButton;
    private Button openMagiskButton;
    private Button rebootButton;
    private Button openManagerButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadClips();
        buildUi();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_AUDIO || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }

        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException exception) {
            Toast.makeText(this, "Could not keep access to that file. Choose it again after restarting.", Toast.LENGTH_LONG).show();
        }
        clips.add(new Clip(displayName(uri), uri));
        saveClips();
        renderClips();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);

        TextView title = new TextView(this);
        title.setText("Quest Soundboard");
        title.setTextSize(26);
        content.addView(title, matchWrap());

        TextView notice = new TextView(this);
        notice.setText("Send-to-mic supports PCM 16-bit WAV in enabled apps using Java AudioRecord and native AAudio. Oboe works only when it uses AAudio.");
        notice.setTextSize(16);
        notice.setPadding(0, dp(12), 0, dp(16));
        content.addView(notice, matchWrap());

        TextView setupTitle = new TextView(this);
        setupTitle.setText("Microphone setup");
        setupTitle.setTextSize(20);
        setupTitle.setPadding(0, dp(8), 0, dp(4));
        content.addView(setupTitle, matchWrap());

        setupStatus = new TextView(this);
        setupStatus.setText("Check Magisk and install LSPosed prerequisites for app-level mic injection.");
        setupStatus.setTextSize(15);
        setupStatus.setPadding(0, 0, 0, dp(8));
        content.addView(setupStatus, matchWrap());

        setupButton = new Button(this);
        setupButton.setText("Check / install LSPosed");
        setupButton.setOnClickListener(view -> checkAndInstallSetup());
        content.addView(setupButton, matchWrap());

        openMagiskButton = new Button(this);
        openMagiskButton.setText("Open Magisk");
        openMagiskButton.setVisibility(ViewGroup.GONE);
        openMagiskButton.setOnClickListener(view -> openPackage("com.topjohnwu.magisk"));
        content.addView(openMagiskButton, matchWrap());

        rebootButton = new Button(this);
        rebootButton.setText("Reboot headset");
        rebootButton.setVisibility(ViewGroup.GONE);
        rebootButton.setOnClickListener(view -> confirmReboot());
        content.addView(rebootButton, matchWrap());

        openManagerButton = new Button(this);
        openManagerButton.setText("Open LSPosed Manager");
        openManagerButton.setVisibility(ViewGroup.GONE);
        openManagerButton.setOnClickListener(view -> openPackage("org.lsposed.manager"));
        content.addView(openManagerButton, matchWrap());

        micStatus = new TextView(this);
        micStatus.setTextSize(16);
        micStatus.setPadding(0, 0, 0, dp(12));
        content.addView(micStatus, matchWrap());

        Button add = new Button(this);
        add.setText("Add audio");
        add.setOnClickListener(view -> chooseAudio());
        content.addView(add, matchWrap());

        Button stopMic = new Button(this);
        stopMic.setText("Stop mic sound");
        stopMic.setOnClickListener(view -> stopMic());
        content.addView(stopMic, matchWrap());

        Button stop = new Button(this);
        stop.setText("Stop");
        stop.setOnClickListener(view -> stopPlayback());
        content.addView(stop, matchWrap());

        clipList = new LinearLayout(this);
        clipList.setOrientation(LinearLayout.VERTICAL);
        content.addView(clipList, matchWrap());
        setContentView(scroll);
        renderClips();
        renderMicStatus();
    }

    private void checkAndInstallSetup() {
        setupButton.setEnabled(false);
        setupStatus.setText("Checking Magisk and LSPosed...");
        SetupInstaller.checkAndInstall(this, result -> {
            setupButton.setEnabled(true);
            setupStatus.setText(result.message);
            openMagiskButton.setVisibility(result.showMagisk ? ViewGroup.VISIBLE : ViewGroup.GONE);
            rebootButton.setVisibility(result.showReboot ? ViewGroup.VISIBLE : ViewGroup.GONE);
            openManagerButton.setVisibility(result.showManager ? ViewGroup.VISIBLE : ViewGroup.GONE);
        });
    }

    private void confirmReboot() {
        new AlertDialog.Builder(this)
                .setTitle("Reboot headset?")
                .setMessage("Save your work first. The headset will restart to finish Magisk and LSPosed setup.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reboot", (dialog, which) -> SetupInstaller.reboot(
                        this, message -> Toast.makeText(this, message, Toast.LENGTH_LONG).show()))
                .show();
    }

    private void openPackage(String packageName) {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            Toast.makeText(this, "That manager app is not installed yet.", Toast.LENGTH_LONG).show();
            return;
        }
        startActivity(launch);
    }

    private void chooseAudio() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, PICK_AUDIO);
    }

    private void renderClips() {
        clipList.removeAllViews();
        if (clips.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No sounds yet. Add an audio file to begin.");
            empty.setPadding(0, dp(18), 0, dp(8));
            clipList.addView(empty, matchWrap());
            return;
        }

        for (int i = 0; i < clips.size(); i++) {
            final int index = i;
            Clip clip = clips.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setOrientation(LinearLayout.HORIZONTAL);

            TextView name = new TextView(this);
            name.setText(clip.name);
            name.setSingleLine(true);
            row.addView(name, new LinearLayout.LayoutParams(0, dp(56), 1));

            Button play = new Button(this);
            play.setText("Play");
            play.setOnClickListener(view -> playClip(clips.get(index)));
            row.addView(play, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));

            Button send = new Button(this);
            send.setText("Send to mic");
            send.setOnClickListener(view -> sendToMic(clips.get(index)));
            row.addView(send, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));

            Button remove = new Button(this);
            remove.setText("Remove");
            remove.setOnClickListener(view -> {
                if (index < clips.size()) {
                    if (getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE)
                            .getString(PcmProvider.CLIP_URI_KEY, "").equals(clips.get(index).uri.toString())) {
                        stopMic();
                    }
                    clips.remove(index);
                    saveClips();
                    renderClips();
                }
            });
            row.addView(remove, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));
            clipList.addView(row, matchWrap());
        }
    }

    private void sendToMic(Clip clip) {
        stopPlayback();
        File pcmFile = new File(getFilesDir(), "mic-" + System.currentTimeMillis() + ".pcm");
        try {
            WavPcm.Metadata metadata = WavPcm.extract(getContentResolver(), clip.uri, pcmFile);
            boolean saved = getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE).edit()
                    .putString(PcmProvider.FILE_KEY, pcmFile.getAbsolutePath())
                    .putString(PcmProvider.CLIP_URI_KEY, clip.uri.toString())
                    .putInt(PcmProvider.RATE_KEY, metadata.sampleRate)
                    .putInt(PcmProvider.CHANNELS_KEY, metadata.channels)
                    .putLong(PcmProvider.GENERATION_KEY, nextGeneration())
                    .putBoolean(PcmProvider.ACTIVE_KEY, true)
                    .commit();
            if (!saved) {
                pcmFile.delete();
                getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE).edit()
                        .putBoolean(PcmProvider.ACTIVE_KEY, false)
                        .remove(PcmProvider.FILE_KEY)
                        .remove(PcmProvider.CLIP_URI_KEY)
                        .commit();
                renderMicStatus();
                Toast.makeText(this, "Could not save mic playback state.", Toast.LENGTH_LONG).show();
                return;
            }
            cleanupPcmFiles(pcmFile);
            renderMicStatus();
            Toast.makeText(this, "Sending this WAV once to enabled apps' Java microphone capture.", Toast.LENGTH_LONG).show();
        } catch (IOException | SecurityException exception) {
            if (!pcmFile.delete()) {
                pcmFile.deleteOnExit();
            }
            String message = exception.getMessage();
            Toast.makeText(this, message == null ? "Could not send this audio to the microphone." : message, Toast.LENGTH_LONG).show();
        }
    }

    private void stopMic() {
        String currentPath = activePcmPath();
        boolean saved = getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE).edit()
                .putBoolean(PcmProvider.ACTIVE_KEY, false)
                .putLong(PcmProvider.GENERATION_KEY, nextGeneration())
                .remove(PcmProvider.FILE_KEY)
                .remove(PcmProvider.CLIP_URI_KEY)
                .commit();
        if (saved && currentPath != null) {
            cleanupPcmFiles(null);
        }
        renderMicStatus();
        if (!saved) {
            Toast.makeText(this, "Could not save the stop state; the mic feed may persist.", Toast.LENGTH_LONG).show();
        }
    }

    private String activePcmPath() {
        return getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE)
                .getString(PcmProvider.FILE_KEY, null);
    }

    private void cleanupPcmFiles(File keep) {
        File[] files = getFilesDir().listFiles((directory, name) -> name.startsWith("mic-") && name.endsWith(".pcm"));
        if (files == null) {
            return;
        }
        boolean failed = false;
        for (File file : files) {
            if ((keep == null || !file.equals(keep)) && file.exists() && !file.delete()) {
                failed = true;
            }
        }
        if (failed) {
            Toast.makeText(this, "Could not remove an old microphone clip from app storage.", Toast.LENGTH_LONG).show();
        }
    }

    private long nextGeneration() {
        return getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE)
                .getLong(PcmProvider.GENERATION_KEY, 0) + 1;
    }

    private void renderMicStatus() {
        if (micStatus == null) {
            return;
        }
        boolean active = getSharedPreferences(PcmProvider.PREFS, MODE_PRIVATE)
                .getBoolean(PcmProvider.ACTIVE_KEY, false);
        micStatus.setText(active ? "Mic sound: active" : "Mic sound: off");
    }

    private void playClip(Clip clip) {
        stopPlayback();
        MediaPlayer next = new MediaPlayer();
        player = next;
        try {
            next.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            next.setDataSource(this, clip.uri);
            next.setOnPreparedListener(MediaPlayer::start);
            next.setOnCompletionListener(completed -> {
                completed.release();
                if (player == completed) {
                    player = null;
                }
            });
            next.setOnErrorListener((failed, what, extra) -> {
                failed.release();
                if (player == failed) {
                    player = null;
                }
                Toast.makeText(this, "Could not play this audio file.", Toast.LENGTH_LONG).show();
                return true;
            });
            next.prepareAsync();
        } catch (IOException | IllegalStateException exception) {
            next.release();
            player = null;
            Toast.makeText(this, "Could not open this audio file.", Toast.LENGTH_LONG).show();
        }
    }

    private void stopPlayback() {
        if (player != null) {
            try {
                if (player.isPlaying()) {
                    player.stop();
                }
            } catch (IllegalStateException ignored) {
                // The player may still be preparing.
            }
            player.release();
            player = null;
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    return cursor.getString(column);
                }
            }
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "Audio clip" : segment;
    }

    private void loadClips() {
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(CLIPS_KEY, "[]");
        try {
            JSONArray array = new JSONArray(saved);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                clips.add(new Clip(item.getString("name"), Uri.parse(item.getString("uri"))));
            }
        } catch (JSONException exception) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(CLIPS_KEY).apply();
        }
    }

    private void saveClips() {
        JSONArray array = new JSONArray();
        for (Clip clip : clips) {
            JSONObject item = new JSONObject();
            try {
                item.put("name", clip.name);
                item.put("uri", clip.uri.toString());
                array.put(item);
            } catch (JSONException exception) {
                throw new IllegalStateException("Could not save an audio clip", exception);
            }
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(CLIPS_KEY, array.toString()).apply();
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        stopPlayback();
        super.onDestroy();
    }

    private static final class Clip {
        final String name;
        final Uri uri;

        Clip(String name, Uri uri) {
            this.name = name;
            this.uri = uri;
        }
    }
}

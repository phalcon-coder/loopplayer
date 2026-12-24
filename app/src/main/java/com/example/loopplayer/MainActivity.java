package com.example.loopplayer;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import java.util.Collections;

public class MainActivity extends Activity {
    private BaseAdapter adapter;
    private Button toggle;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Playlist.load(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        root.addView(button("+ Add music", v -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("audio/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 1)));

        ListView list = new ListView(this);
        adapter = new BaseAdapter() {
            public int getCount() { return Playlist.tracks.size(); }
            public Object getItem(int i) { return Playlist.tracks.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) { return row(i); }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bar = new LinearLayout(this);
        toggle = button("Play", v -> send(PlayerService.TOGGLE, 0));
        for (Button b : new Button[]{button("Prev", v -> send(PlayerService.PREV, 0)), toggle,
                button("Next", v -> send(PlayerService.NEXT, 0))})
            bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(bar);
        setContentView(root);

        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 2);
    }

    private View row(int i) {
        Playlist.Track t = Playlist.tracks.get(i);
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(this);
        name.setText((t == PlayerService.current ? "♪ " : "") + t.name);
        name.setTextSize(16);
        name.setMaxLines(2);
        name.setPadding(32, 32, 16, 32);
        if (t == PlayerService.current) name.setTextColor(0xFF4DD0E1);
        name.setOnClickListener(v -> send(PlayerService.PLAY, i));
        r.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        int w = (int) (48 * getResources().getDisplayMetrics().density);
        r.addView(button("▲", v -> move(i, i - 1)), w, w);
        r.addView(button("▼", v -> move(i, i + 1)), w, w);
        r.addView(button("✕", v -> {
            Playlist.tracks.remove(i);
            changed();
        }), w, w);
        return r;
    }

    private Button button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(click);
        return b;
    }

    private void move(int from, int to) {
        if (to < 0 || to >= Playlist.tracks.size()) return;
        Collections.swap(Playlist.tracks, from, to);
        changed();
    }

    private void changed() {
        Playlist.save(this);
        refresh();
    }

    private void send(String action, int index) {
        if (Playlist.tracks.isEmpty()) return;
        startForegroundService(new Intent(this, PlayerService.class)
                .setAction(action).putExtra("index", index));
    }

    private void refresh() {
        adapter.notifyDataSetChanged();
        toggle.setText(PlayerService.playing ? "Pause" : "Play");
    }

    @Override protected void onResume() {
        super.onResume();
        PlayerService.listener = this::refresh;
        refresh();
    }

    @Override protected void onPause() {
        PlayerService.listener = null;
        super.onPause();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null) return;
        ClipData clip = data.getClipData();
        if (clip == null) add(data.getData());
        else for (int i = 0; i < clip.getItemCount(); i++) add(clip.getItemAt(i).getUri());
        changed();
    }

    private void add(Uri uri) {
        try { // keep access to the file after the app restarts
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        String name = "Unknown song";
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) { }
        Playlist.tracks.add(new Playlist.Track(uri.toString(), name));
    }
}

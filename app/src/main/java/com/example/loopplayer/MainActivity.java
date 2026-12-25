package com.example.loopplayer;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;

public class MainActivity extends Activity {
    private BaseAdapter adapter;
    private Button toggle;
    private ImageView cover;
    private TextView title, time;
    private SeekBar seek;
    private boolean seeking;
    private Playlist.Track dragged;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            progress();
            handler.postDelayed(this, 500);
        }
    };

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
        list.setOnTouchListener((v, e) -> drag(list, e));

        LinearLayout now = new LinearLayout(this);
        now.setGravity(Gravity.CENTER_VERTICAL);
        now.setPadding(dp(12), dp(8), dp(12), 0);
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        now.addView(cover, dp(64), dp(64));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, 0, 0);
        title = new TextView(this);
        title.setSingleLine();
        time = new TextView(this);
        info.addView(title);
        info.addView(time);
        now.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(now);

        seek = new SeekBar(this);
        seek.setPadding(dp(20), dp(12), dp(20), dp(12));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) { }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                send(PlayerService.SEEK, s.getProgress());
            }
        });
        root.addView(seek);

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
        TextView handle = new TextView(this); // drag from here
        handle.setText("≡");
        handle.setTextSize(24);
        handle.setGravity(Gravity.CENTER);
        r.addView(handle, 0, new LinearLayout.LayoutParams(dp(56), dp(56)));
        r.addView(button("✕", v -> {
            Playlist.tracks.remove(i);
            changed();
        }), dp(48), dp(48));
        r.setBackgroundColor(t == dragged ? 0x44FFFFFF : Color.TRANSPARENT);
        return r;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** Dragging that starts on the left handle moves the song; anything else scrolls as usual. */
    private boolean drag(ListView list, MotionEvent e) {
        int at = list.pointToPosition((int) e.getX(), (int) e.getY());
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            if (e.getX() > dp(56) || at < 0) return false;
            dragged = Playlist.tracks.get(at);
            adapter.notifyDataSetChanged();
            return true;
        }
        if (dragged == null) return false;
        if (e.getAction() == MotionEvent.ACTION_MOVE) {
            int from = Playlist.tracks.indexOf(dragged);
            if (at >= 0 && at != from) {
                Playlist.tracks.add(at, Playlist.tracks.remove(from));
                adapter.notifyDataSetChanged();
            }
            if (e.getY() < dp(48)) list.scrollListBy(-dp(12));
            else if (e.getY() > list.getHeight() - dp(48)) list.scrollListBy(dp(12));
        } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
            dragged = null;
            changed();
        }
        return true;
    }

    private void progress() {
        int duration = PlayerService.duration(), position = PlayerService.position();
        seek.setEnabled(duration > 0);
        seek.setMax(duration);
        if (!seeking) seek.setProgress(position);
        time.setText(clock(position) + " / " + clock(duration));
    }

    private String clock(int ms) {
        return String.format(java.util.Locale.US, "%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    private Button button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(click);
        return b;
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
        title.setText(PlayerService.current == null ? "Not playing" : PlayerService.current.name);
        cover.setImageBitmap(PlayerService.art);
        progress();
    }

    @Override protected void onResume() {
        super.onResume();
        PlayerService.listener = this::refresh;
        refresh();
        handler.post(tick);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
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

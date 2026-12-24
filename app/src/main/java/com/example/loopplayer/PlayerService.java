package com.example.loopplayer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;

public class PlayerService extends Service {
    static final String PLAY = "play", TOGGLE = "toggle", NEXT = "next", PREV = "prev", STOP = "stop";
    static Playlist.Track current;
    static boolean playing;
    static Runnable listener;

    private MediaPlayer player;
    private boolean ready, resumeAfterFocus;
    private int failures, lastIndex;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private final AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pause(); }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        Playlist.load(this);
        audio = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(change -> {
                    if (change == AudioManager.AUDIOFOCUS_LOSS) {
                        pause();
                    } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        boolean was = playing;
                        pause();
                        resumeAfterFocus = was;
                    } else if (change == AudioManager.AUDIOFOCUS_GAIN && resumeAfterFocus) {
                        resume();
                    }
                }).build();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("play", "Playback", NotificationManager.IMPORTANCE_LOW));
        registerReceiver(unplugged, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? STOP : intent.getAction();
        showNotification(); // must happen promptly after startForegroundService
        if (PLAY.equals(action)) { failures = 0; play(intent.getIntExtra("index", 0)); }
        else if (TOGGLE.equals(action)) {
            if (playing) pause();
            else if (ready) resume();
            else play(Math.max(Playlist.tracks.indexOf(current), 0));
        }
        else if (NEXT.equals(action)) step(1);
        else if (PREV.equals(action)) step(-1);
        else quit();
        return START_NOT_STICKY;
    }

    /** Looks up the current song's position each time, so reordering is respected. */
    private void step(int d) {
        int i = Playlist.tracks.indexOf(current);
        // If the current song was removed, the next one has moved into its old position.
        if (i < 0) i = d > 0 ? lastIndex - 1 : lastIndex;
        play(i + d);
    }

    private void play(int index) {
        int size = Playlist.tracks.size();
        if (size == 0) { quit(); return; }
        lastIndex = Math.floorMod(index, size); // wraps around: repeats the whole list
        current = Playlist.tracks.get(lastIndex);
        release();
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        playing = true;
        player = new MediaPlayer();
        player.setAudioAttributes(attrs);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setOnPreparedListener(p -> {
            ready = true;
            failures = 0;
            if (playing) p.start();
        });
        player.setOnCompletionListener(p -> step(1));
        player.setOnErrorListener((p, what, extra) -> { skipBroken(); return true; });
        try {
            player.setDataSource(this, Uri.parse(current.uri));
            player.prepareAsync();
        } catch (Exception e) {
            new Handler(Looper.getMainLooper()).post(this::skipBroken);
        }
        update();
    }

    private void skipBroken() {
        Toast.makeText(this, "Can't play " + current.name, Toast.LENGTH_SHORT).show();
        if (++failures >= Playlist.tracks.size()) quit();
        else step(1);
    }

    private void pause() {
        resumeAfterFocus = false;
        if (!playing) return;
        playing = false;
        if (ready) player.pause();
        update();
    }

    private void resume() {
        resumeAfterFocus = false;
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        playing = true;
        if (ready) player.start();
        update();
    }

    private void release() {
        ready = false;
        if (player != null) { player.release(); player = null; }
    }

    private void update() {
        showNotification();
        if (listener != null) listener.run();
    }

    private Notification.Action button(int icon, String label, String action) {
        PendingIntent p = PendingIntent.getService(this, 0,
                new Intent(this, PlayerService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, icon), label, p).build();
    }

    private void showNotification() {
        Notification n = new Notification.Builder(this, "play")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(current == null ? "Loop Player" : current.name)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .addAction(button(android.R.drawable.ic_media_previous, "Previous", PREV))
                .addAction(button(android.R.drawable.ic_media_pause, playing ? "Pause" : "Play", TOGGLE))
                .addAction(button(android.R.drawable.ic_media_next, "Next", NEXT))
                .addAction(button(android.R.drawable.ic_delete, "Stop", STOP))
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
                .build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    private void quit() {
        release();
        playing = false;
        current = null;
        audio.abandonAudioFocusRequest(focus);
        if (listener != null) listener.run();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        release();
        playing = false;
        unregisterReceiver(unplugged);
        if (listener != null) listener.run();
        super.onDestroy();
    }
}

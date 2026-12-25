package com.example.loopplayer;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;

public class PlayerService extends Service {
    static final String PLAY = "play", TOGGLE = "toggle", NEXT = "next", PREV = "prev", STOP = "stop", SEEK = "seek";
    static Playlist.Track current;
    static boolean playing;
    static Runnable listener;
    static Bitmap art;
    private static PlayerService self;
    private MediaSession session;

    static int position() { return self != null && self.ready ? self.player.getCurrentPosition() : 0; }
    static int duration() { return self != null && self.ready ? Math.max(self.player.getDuration(), 0) : 0; }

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
        self = this;
        session = new MediaSession(this, "LoopPlayer");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!playing) toggle(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { step(1); }
            @Override public void onSkipToPrevious() { step(-1); }
            @Override public void onSeekTo(long ms) { seek((int) ms); }
            @Override public void onStop() { quit(); }
            @Override public void onCustomAction(String a, Bundle b) { if (STOP.equals(a)) quit(); }
        });
        session.setActive(true);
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
        else if (TOGGLE.equals(action)) toggle();
        else if (SEEK.equals(action)) {
            if (current == null) quit();
            else seek(intent.getIntExtra("index", 0));
        }
        else if (NEXT.equals(action)) step(1);
        else if (PREV.equals(action)) step(-1);
        else quit();
        return START_NOT_STICKY;
    }

    private void toggle() {
        if (playing) pause();
        else if (ready) resume();
        else play(Math.max(Playlist.tracks.indexOf(current), 0));
    }

    private void seek(int ms) {
        if (ready) player.seekTo(ms); // onSeekComplete refreshes the controls
    }

    private Bitmap loadArt(Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            byte[] data = r.getEmbeddedPicture();
            if (data != null) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, o);
                o.inSampleSize = Math.max(1, Math.max(o.outWidth, o.outHeight) / 512);
                o.inJustDecodeBounds = false;
                Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (b != null) return b;
            }
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        // No cover inside the file: draw a music note instead.
        Bitmap b = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF5E4B8B);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextSize(260);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText("♫", 256, 345, p);
        return b;
    }

    /** Feeds the system media panel: title, cover, length, position and buttons. */
    private void publish() {
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, current == null ? "Loop Player" : current.name)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration())
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_STOP)
                .addCustomAction(STOP, "Stop", android.R.drawable.ic_delete)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position(), playing ? 1f : 0f)
                .build());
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
        art = loadArt(Uri.parse(current.uri));
        player = new MediaPlayer();
        player.setAudioAttributes(attrs);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setOnPreparedListener(p -> {
            ready = true;
            failures = 0;
            if (playing) p.start();
            update();
        });
        player.setOnSeekCompleteListener(p -> update());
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
        publish();
        Notification n = new Notification.Builder(this, "play")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(current == null ? "Loop Player" : current.name)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .addAction(button(android.R.drawable.ic_media_previous, "Previous", PREV))
                .addAction(button(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Pause" : "Play", TOGGLE))
                .addAction(button(android.R.drawable.ic_media_next, "Next", NEXT))
                .addAction(button(android.R.drawable.ic_delete, "Stop", STOP))
                .setLargeIcon(art)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    private void quit() {
        release();
        playing = false;
        current = null;
        art = null;
        audio.abandonAudioFocusRequest(focus);
        if (listener != null) listener.run();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        release();
        playing = false;
        unregisterReceiver(unplugged);
        session.release();
        self = null;
        if (listener != null) listener.run();
        super.onDestroy();
    }
}

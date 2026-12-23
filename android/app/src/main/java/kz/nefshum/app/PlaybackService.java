package kz.nefshum.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Keeps the app alive while music plays and shows media controls
 * in the notification shade and on the lock screen.
 */
public class PlaybackService extends Service {
    static final String CHANNEL = "playback";
    static final String ACT_PREV = "kz.nefshum.PREV", ACT_TOGGLE = "kz.nefshum.TOGGLE", ACT_NEXT = "kz.nefshum.NEXT";
    static PlaybackService instance;

    MediaSession session;
    PowerManager.WakeLock wake;
    String title = "nefshum", artist = "", artUrl = "";
    boolean playing = false;
    Bitmap art;
    long pos = PlaybackState.PLAYBACK_POSITION_UNKNOWN, dur = 0;

    /** Headphones pulled out: pause instead of playing out loud. */
    final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { MainActivity.command("pause"); }
    };

    /** Called from the page through the JS bridge. */
    static void update(Context ctx, String title, String artist, boolean playing, String artUrl) {
        PlaybackService s = instance;
        if (s != null) {
            s.apply(title, artist, playing, artUrl);
            return;
        }
        if (!playing) return;
        Intent i = new Intent(ctx, PlaybackService.class)
                .putExtra("title", title).putExtra("artist", artist)
                .putExtra("playing", true).putExtra("art", artUrl);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
        } catch (Exception ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Музыка", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        session = new MediaSession(this, "nefshum");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { MainActivity.command("play"); }
            @Override public void onPause() { MainActivity.command("pause"); }
            @Override public void onSkipToNext() { MainActivity.command("next"); }
            @Override public void onSkipToPrevious() { MainActivity.command("prev"); }
            @Override public void onSeekTo(long ms) { pos = ms; MainActivity.seek(ms); paintState(); }
        });
        session.setActive(true);
        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nefshum:playback");
        wake.setReferenceCounted(false);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String a = intent.getAction();
            if (ACT_PREV.equals(a)) MainActivity.command("prev");
            else if (ACT_TOGGLE.equals(a)) MainActivity.command("toggle");
            else if (ACT_NEXT.equals(a)) MainActivity.command("next");
            else if (intent.hasExtra("title")) {
                title = intent.getStringExtra("title");
                artist = intent.getStringExtra("artist");
                playing = intent.getBooleanExtra("playing", false);
                artUrl = intent.getStringExtra("art");
            }
        }
        goForeground();
        loadArt(artUrl);
        return START_NOT_STICKY;
    }

    void apply(String t, String ar, boolean p, String url) {
        String nt = t == null || t.isEmpty() ? "nefshum" : t;
        if (!nt.equals(title)) { pos = 0; dur = 0; }
        title = nt;
        artist = ar == null ? "" : ar;
        playing = p;
        if (url != null && !url.equals(artUrl)) { artUrl = url; art = null; loadArt(url); }
        goForeground();
    }

    void progress(long p, long d) {
        boolean newLength = d != dur;
        pos = p; dur = d;
        if (newLength) paintMeta();
        paintState();
    }

    void paintMeta() {
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        if (dur > 0) m.putLong(MediaMetadata.METADATA_KEY_DURATION, dur);
        session.setMetadata(m.build());
    }

    void paintState() {
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? 1f : 0f)
                .build());
    }

    void goForeground() {
        paintMeta();
        paintState();
        if (playing) wake.acquire(4 * 60 * 60 * 1000L); else if (wake.isHeld()) wake.release();

        Notification n = build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    Notification build() {
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), imm);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(artist)
                .setLargeIcon(art)
                .setContentIntent(open)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Назад", action(ACT_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "Пауза" : "Играть", action(ACT_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Дальше", action(ACT_NEXT, 3)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    PendingIntent action(String act, int code) {
        int imm = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        return PendingIntent.getService(this, code, new Intent(this, PlaybackService.class).setAction(act), imm);
    }

    void loadArt(String url) {
        if (url == null || url.isEmpty() || art != null) return;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                try (InputStream in = c.getInputStream()) {
                    Bitmap bm = BitmapFactory.decodeStream(in);
                    if (bm != null && url.equals(artUrl)) { art = bm; new android.os.Handler(getMainLooper()).post(this::goForeground); }
                }
            } catch (Exception ignored) { }
        }).start();
    }

    @Override
    public void onDestroy() {
        instance = null;
        try { unregisterReceiver(noisy); } catch (Exception ignored) { }
        if (wake != null && wake.isHeld()) wake.release();
        if (session != null) session.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

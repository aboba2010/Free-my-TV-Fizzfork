package io.freemytv;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.text.TextUtils;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What any app is playing (title, artist or channel, the app, cover art), from the media session each app publishes for
 * the remote's play/pause and the Assistant: one way for music, videos, radio and live streams alike. Reading the
 * sessions needs this notification listener allowed (HomeMode does it while Home Settings' Now Playing widget is on); it
 * never reads a notification and asks the system to unbind it at once, so no process stays up for it.
 *
 * The home screen's mini player (the clock slab's now-playing face, GlassHome.drawNowPlaying) also drives the playing
 * session through its own transport controls: pause/resume and next/previous track.
 */
public class NowPlaying extends NotificationListenerService {

    @Override public void onListenerConnected() {
        requestUnbind();
    }

    private static final float[] STILL = {0.55f, 1, 0.75f}, PERIOD_MS = {170, 230, 200};

    /** The bars' width for text of this cap height (drawBars). */
    static float barsWidth(float cap) {
        return cap * 1.12f;
    }

    /** Three level bars before the title, standing on its baseline, `cap` tall: still, or bouncing like a level meter. */
    static void drawBars(Canvas c, float x, float base, float cap, Paint p, boolean moving, RectF r) {
        long t = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            float level = moving ? 0.3f + 0.7f * Math.abs((float) Math.sin(t / PERIOD_MS[i] + i * 1.3f)) : STILL[i];
            float bx = x + i * cap * 0.42f;
            r.set(bx, base - cap * level, bx + cap * 0.28f, base);
            c.drawRoundRect(r, cap * 0.14f, cap * 0.14f, p);
        }
    }

    static ComponentName component(Context c) {
        return new ComponentName(c, NowPlaying.class);
    }

    /** Whether Android lets us read the sessions: our listener is allowed. */
    static boolean allowed(Context c) {
        try {
            c.getSystemService(MediaSessionManager.class).getActiveSessions(component(c));
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    private static boolean asked;

    /**
     * A screen's watch: start() when it shows, stop() when it's hidden. text is null while nothing plays. A track
     * paused from the mini player stays on the slab (text and the rest still there, `trackPlaying` false), so the same
     * buttons can resume it; it goes away when its app drops it (session gone, another track, or another app plays).
     */
    static final class Watch implements MediaSessionManager.OnActiveSessionsChangedListener {
        private final Context context;
        private final Runnable changed;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final List<MediaController> controllers = new ArrayList<>();
        private final Map<String, String> labels = new HashMap<>();   // some players report every second
        private final MediaController.Callback callback = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState state) { update(); }
            @Override public void onMetadataChanged(MediaMetadata metadata) { update(); }
            @Override public void onSessionDestroyed() { update(); }
        };
        private boolean on;
        volatile String text;
        /** The title alone (the app's package when it gives none): the line's other parts can change every second. */
        volatile String title;
        /** The parts of what plays, for the clock slab's mini player: track title, artist (subtitle) and app name. */
        volatile String trackTitle, trackArtist, trackApp;
        /** The track's cover art from the session's metadata (null when the app gives none: the slab draws a tile). */
        volatile Bitmap artwork;
        /** True while the track is actually playing (false while paused from the mini player, or buffering stalled). */
        volatile boolean trackPlaying;
        /** The app's PlaybackState actions and the track's length (ms; 0 when it gives none). */
        volatile long actions;
        volatile long durationMs;
        private MediaController current;   // the session whose track is on the slab
        private String keptKey;            // "package|title" of a track paused from the mini player: kept on the slab
        private long holdUntil;            // while skipping: the app may drop its session for a few seconds before the next track
        private MediaController holdController;
        private String holdTitle;
        private final Runnable holdEnd = () -> {
            if (holdUntil == 0) return;
            releaseHold();
            update();
        };

        /** Keeps the last track on the slab while the player replaces its session for the next or previous one. */
        private void holdAcrossSkip() {
            if (text == null) return;
            holdController = current;
            holdTitle = title;
            holdUntil = SystemClock.uptimeMillis() + 8000;
            handler.removeCallbacks(holdEnd);
            handler.postDelayed(holdEnd, 8000);
        }

        private void releaseHold() {
            holdUntil = 0;
            holdController = null;
            holdTitle = null;
            handler.removeCallbacks(holdEnd);
        }

        Watch(Context c, Runnable changed) {
            context = c;
            this.changed = changed;
        }

        void start() {
            if (on || !Prefs.nowPlaying()) return;   // off in Home Settings: nothing watched at all
            MediaSessionManager m = context.getSystemService(MediaSessionManager.class);
            try {
                m.addOnActiveSessionsChangedListener(this, component(context), handler);
                on = true;
                onActiveSessionsChanged(m.getActiveSessions(component(context)));
            } catch (SecurityException e) {
                // On, but not allowed (it was on when Original or the watchdog took it back): asked once, as Free My TV
                // mode's switch itself never allows it. A TV that refused it shows the row unavailable instead.
                if (!asked && Capabilities.adb(context) && !Capabilities.refused(context, Capabilities.LISTENER)) {
                    asked = true;
                    HomeMode.nowPlayingAccess(context);
                }
            }
        }

        void stop() {
            if (!on) return;
            on = false;
            releaseHold();
            context.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(this);
            onActiveSessionsChanged(null);
        }

        @Override public void onActiveSessionsChanged(List<MediaController> sessions) {
            for (MediaController mc : controllers) mc.unregisterCallback(callback);
            controllers.clear();
            if (sessions != null && on) {
                for (MediaController mc : sessions) {
                    mc.registerCallback(callback, handler);
                    controllers.add(mc);
                }
            }
            update();
        }

        private void update() {
            MediaController chosen = null;
            boolean activeNow = false;
            for (MediaController mc : controllers) {   // most recent first
                PlaybackState s = mc.getPlaybackState();
                int state = s == null ? PlaybackState.STATE_NONE : s.getState();
                // A stream that buffers is still playing: the line doesn't blink back to the prices.
                if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                        || state == PlaybackState.STATE_CONNECTING) {
                    chosen = mc;
                    activeNow = true;
                    break;
                }
            }
            if (chosen == null && keptKey != null) {
                // A track paused from the mini player stays on the slab so the play button there brings it back.
                for (MediaController mc : controllers) {
                    PlaybackState s = mc.getPlaybackState();
                    MediaMetadata m = mc.getMetadata();
                    if (s == null || s.getState() != PlaybackState.STATE_PAUSED || m == null) continue;
                    if (keptKey.equals(mc.getPackageName() + "|" + titleOf(mc, m))) {
                        chosen = mc;
                        break;
                    }
                }
                if (chosen == null) keptKey = null;
            }
            // A skip (YouTube TV) destroys the session and makes a new one a few seconds later: keep the slab up and the
            // focus on its buttons until the new track arrives (or the hold ends, so a player that really stopped clears).
            if (chosen == null && holdUntil != 0) {
                if (SystemClock.uptimeMillis() < holdUntil) return;
                releaseHold();
            }
            String now = null, nowTitle = null, nowArtist = null, nowApp = null;
            Bitmap art = null;
            long acts = 0;
            long dur = 0;
            if (chosen != null) {
                now = describe(chosen);
                if (now == null) {
                    chosen = null;
                    activeNow = false;
                } else {
                    MediaMetadata m = chosen.getMetadata();
                    PlaybackState s = chosen.getPlaybackState();
                    nowTitle = titleOf(chosen, m);
                    nowArtist = artistOf(m);
                    nowApp = appName(chosen.getPackageName());
                    art = artworkOf(m);
                    acts = s == null ? 0 : s.getActions();
                    dur = m == null ? 0 : Math.max(0, m.getLong(MediaMetadata.METADATA_KEY_DURATION));
                }
            }
            if (holdUntil != 0) {
                long up = SystemClock.uptimeMillis();
                if (chosen == null && up < holdUntil) return;
                // The session may clear its metadata briefly between tracks: don't flash its package name.
                if (chosen != null && !hasTitle(chosen) && up < holdUntil) return;
                if (up >= holdUntil || chosen != null && (chosen != holdController || !Objects.equals(nowTitle, holdTitle))) {
                    releaseHold();   // skipped to a new track or session; an old session winding down is not the new track
                }
            }
            current = chosen;
            boolean same = Objects.equals(now, text) && activeNow == trackPlaying && acts == actions && dur == durationMs
                    && Objects.equals(nowTitle, trackTitle) && Objects.equals(nowArtist, trackArtist)
                    && Objects.equals(nowApp, trackApp)
                    && (art == artwork || art != null && artwork != null && art.sameAs(artwork));
            trackPlaying = activeNow;
            if (same) return;
            title = nowTitle;
            trackTitle = nowTitle;
            trackArtist = nowArtist;
            trackApp = nowApp;
            artwork = art;
            actions = acts;
            durationMs = dur;
            text = now;
            changed.run();
        }

        private static boolean hasTitle(MediaController mc) {
            MediaMetadata m = mc.getMetadata();
            MediaDescription d = m == null ? null : m.getDescription();
            return d != null && !TextUtils.isEmpty(d.getTitle());
        }

        /** The title the app gives the track, or its package name when it gives none. */
        private static String titleOf(MediaController mc, MediaMetadata m) {
            MediaDescription d = m == null ? null : m.getDescription();
            CharSequence t = d == null ? null : d.getTitle();
            return TextUtils.isEmpty(t) ? mc.getPackageName() : t.toString().trim();
        }

        /** The artist: the subtitle most players give, else the metadata's artist tag; null when neither is there. */
        private static String artistOf(MediaMetadata m) {
            if (m == null) return null;
            MediaDescription d = m.getDescription();
            CharSequence sub = d == null ? null : d.getSubtitle();
            if (TextUtils.isEmpty(sub)) sub = m.getText(MediaMetadata.METADATA_KEY_ARTIST);
            return TextUtils.isEmpty(sub) ? null : sub.toString().trim();
        }

        /** The cover art: album art when the app gives one, else its artwork (never the small notification icon). */
        private static Bitmap artworkOf(MediaMetadata m) {
            if (m == null) return null;
            Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            return b == null || b.getWidth() <= 0 || b.getHeight() <= 0 ? null : b;
        }

        private String appName(String pkg) {
            String app = labels.get(pkg);
            if (app == null) {
                try {
                    PackageManager pm = context.getPackageManager();
                    app = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (PackageManager.NameNotFoundException e) {
                    app = "";   // an app without a launcher icon is hidden from us (Android 11+): no name to show
                }
                labels.put(pkg, app);
            }
            return app;
        }

        /** "Title • Artist • App": the parts the app gives, then its name; null when there's none of them. */
        private String describe(MediaController mc) {
            List<String> parts = new ArrayList<>();
            MediaMetadata m = mc.getMetadata();
            MediaDescription d = m == null ? null : m.getDescription();
            if (d != null && !TextUtils.isEmpty(d.getTitle())) parts.add(d.getTitle().toString().trim());
            if (d != null && !TextUtils.isEmpty(d.getSubtitle())) parts.add(d.getSubtitle().toString().trim());
            String app = appName(mc.getPackageName());
            if (!app.isEmpty() && !parts.contains(app)) parts.add(app);
            return parts.isEmpty() ? null : TextUtils.join(" · ", parts);
        }

        /** Pause the track on the slab, or resume a paused one. A track paused here stays on the slab until its app lets it go. */
        void toggle() {
            MediaController mc = current;
            if (mc == null) return;
            PlaybackState s = mc.getPlaybackState();
            MediaController.TransportControls tc = mc.getTransportControls();
            if (s == null || tc == null) return;
            try {
                int state = s.getState();
                if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                        || state == PlaybackState.STATE_CONNECTING) {
                    keptKey = mc.getPackageName() + "|" + titleOf(mc, mc.getMetadata());
                    tc.pause();
                } else {
                    tc.play();
                }
            } catch (RuntimeException e) {
                AppLog.w("now playing toggle: " + e.getClass().getSimpleName());
            }
        }

        /** Next or previous track: the session's own skip, or the remote's media key when the session doesn't offer it. */
        void skip(boolean next) {
            MediaController mc = current;
            if (mc == null) return;
            PlaybackState s = mc.getPlaybackState();
            long wanted = next ? PlaybackState.ACTION_SKIP_TO_NEXT : PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            try {
                if (s != null && (s.getActions() & wanted) != 0) {
                    MediaController.TransportControls tc = mc.getTransportControls();
                    if (tc != null) {
                        holdAcrossSkip();
                        if (next) tc.skipToNext();
                        else tc.skipToPrevious();
                        return;
                    }
                }
            } catch (RuntimeException e) {
                AppLog.w("now playing skip: " + e.getClass().getSimpleName());
            }
            AudioManager am = context.getSystemService(AudioManager.class);
            if (am == null) return;
            int code = next ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            try {
                holdAcrossSkip();
                long t = SystemClock.uptimeMillis();
                am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
                am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
            } catch (RuntimeException e) {
                AppLog.w("now playing key: " + e.getClass().getSimpleName());
            }
        }

        /** How far the track is now (ms): the session's last reported position plus the time since, while it plays. */
        long positionMs() {
            MediaController mc = current;
            if (mc == null) return 0;
            PlaybackState s = mc.getPlaybackState();
            if (s == null) return 0;
            long p = s.getPosition();
            if (p < 0) return 0;
            if (trackPlaying && s.getPlaybackSpeed() > 0) {
                long dt = SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime();
                if (dt > 0 && dt < 12L * 3600_000L) p += (long) (dt * s.getPlaybackSpeed());
            }
            return p;
        }
    }
}

package io.freemytv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lampa's recently watched, as Lampa itself publishes it on Android TV: its "history" preview channel in
 * TvContract (package top.rootu.lampa), one preview program per title, newest first (Lampa gives the newest the
 * highest weight). Lampa stores the card type too: TYPE_TV_SERIES for shows, TYPE_MOVIE for films, so the tabs can
 * split them. Needs READ_TV_LISTINGS, like Continue Watching.
 */
final class LampaHistory {
    private LampaHistory() {}

    static final String PKG = "top.rootu.lampa";
    /** Posters shown on the slab at once: the newest six, well clear of the date badge in the corner. */
    static final int MAX = 6;
    private static final Set<String> HISTORY_NAMES = new HashSet<>(java.util.Arrays.asList(
            "history", "история", "історія", "istoriya"));
    private static String lastLog = "";

    static final class Entry {
        final String title, meta;
        final Uri poster;
        final String posterKey;
        final int type;
        /** Lampa's own intent for this card (MainActivity with the card's id and JSON): opens it straight from here. */
        final String intent;

        Entry(String title, String meta, Uri poster, String posterKey, int type, String intent) {
            this.title = title;
            this.meta = meta;
            this.poster = poster;
            this.posterKey = posterKey;
            this.type = type;
            this.intent = intent;
        }
    }

    static final class History {
        boolean loaded;          // the TV's lists were actually read
        boolean channelFound;    // Lampa's history channel is on the TV
        long channelId = -1;
        String channelName = "";
        int rows;
        final List<Entry> movies = new ArrayList<>();
        final List<Entry> series = new ArrayList<>();
        String signature = "";
    }

    static History empty() {
        return new History();
    }

    /** Reads Lampa's history channel (off the main thread: a content provider query). */
    static History load(Context c) {
        History h = new History();
        if (c.checkSelfPermission(WatchNext.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            h.loaded = true;
            log("lampa: no READ_TV_LISTINGS");
            return h;
        }
        ContentResolver cr = c.getContentResolver();
        StringBuilder names = new StringBuilder();
        try (Cursor cur = cr.query(TvContract.Channels.CONTENT_URI, new String[] {
                TvContract.Channels._ID, TvContract.Channels.COLUMN_PACKAGE_NAME,
                TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA,
                TvContract.Channels.COLUMN_APP_LINK_INTENT_URI}, null, null, null)) {
            if (cur != null) {
                int id = cur.getColumnIndex(TvContract.Channels._ID);
                int pkg = cur.getColumnIndex(TvContract.Channels.COLUMN_PACKAGE_NAME);
                int name = cur.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
                int data = cur.getColumnIndex(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_DATA);
                int link = cur.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI);
                while (cur.moveToNext()) {
                    String p = pkg < 0 ? null : cur.getString(pkg);
                    if (!PKG.equals(p)) continue;
                    long cid = cur.getLong(id);
                    String cname = name < 0 || cur.isNull(name) ? "" : cur.getString(name);
                    String cdata = channelData(cur, data);
                    String clink = link < 0 || cur.isNull(link) ? "" : cur.getString(link);
                    if (names.length() > 0) names.append("; ");
                    names.append(cid).append('/').append(cdata).append('/').append(cname);
                    boolean isHistory = "history".equals(cdata.toLowerCase(Locale.ROOT))
                            || clink.toLowerCase(Locale.ROOT).endsWith("/history")
                            || HISTORY_NAMES.contains(cname.trim().toLowerCase(Locale.ROOT));
                    if (isHistory && !h.channelFound) {
                        h.channelFound = true;
                        h.channelId = cid;
                        h.channelName = cname;
                    }
                }
            }
        } catch (RuntimeException e) {
            AppLog.w("lampa channels: " + e.getMessage());
        }
        h.loaded = true;
        if (h.channelFound) read(cr, h);
        StringBuilder sig = new StringBuilder(h.channelFound + "|" + h.rows);
        for (Entry e : h.movies) sig.append('|').append(e.title).append('@').append(e.type);
        for (Entry e : h.series) sig.append('|').append(e.title).append('@').append(e.type);
        h.signature = sig.toString();
        log("lampa: channels=[" + names + "] history=" + h.channelId + " rows=" + h.rows
                + " movies=" + h.movies.size() + " series=" + h.series.size() + " sig=" + h.signature);
        return h;
    }

    /** AndroidX's PreviewProgram writes Lampa's genre line to the "genre" column (not in the public SDK constants). */
    private static final String COL_GENRE = "genre";

    private static void read(ContentResolver cr, History h) {
        Uri uri = TvContract.buildPreviewProgramsUriForChannel(h.channelId);
        List<Entry> movies = new ArrayList<>(), series = new ArrayList<>();
        try {
            readPrograms(cr, uri, h, movies, series, true);
        } catch (RuntimeException e) {
            // A provider that doesn't know "genre": read again without it (the date and rating still make a meta line).
            AppLog.w("lampa programs (genre): " + e.getMessage());
            movies.clear();
            series.clear();
            h.rows = 0;
            try {
                readPrograms(cr, uri, h, movies, series, false);
            } catch (RuntimeException e2) {
                AppLog.w("lampa programs: " + e2.getMessage());
            }
        }
        h.movies.addAll(movies);
        h.series.addAll(series);
    }

    private static void readPrograms(ContentResolver cr, Uri uri, History h, List<Entry> movies, List<Entry> series,
                                     boolean withGenre) {
        List<String> projection = new ArrayList<>(java.util.Arrays.asList(
                TvContract.PreviewPrograms.COLUMN_TITLE, TvContract.PreviewPrograms.COLUMN_TYPE,
                TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI,
                TvContract.PreviewPrograms.COLUMN_WEIGHT, TvContract.PreviewPrograms.COLUMN_RELEASE_DATE,
                TvContract.PreviewPrograms.COLUMN_REVIEW_RATING, TvContract.PreviewPrograms.COLUMN_INTENT_URI));
        if (withGenre) projection.add(COL_GENRE);
        try (Cursor cur = cr.query(uri, projection.toArray(new String[0]), null, null,
                TvContract.PreviewPrograms.COLUMN_WEIGHT + " DESC")) {
            if (cur == null) return;
            int titleCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_TITLE);
            int typeCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_TYPE);
            int genreCol = withGenre ? cur.getColumnIndex(COL_GENRE) : -1;
            int posterCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI);
            int thumbCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_THUMBNAIL_URI);
            int weightCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_WEIGHT);
            int relCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_RELEASE_DATE);
            int ratingCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_REVIEW_RATING);
            int intentCol = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_INTENT_URI);
            while (cur.moveToNext()) {
                String title = titleCol < 0 || cur.isNull(titleCol) ? null : cur.getString(titleCol);
                if (title == null || title.trim().isEmpty()) continue;
                int type = typeCol < 0 || cur.isNull(typeCol) ? 0 : cur.getInt(typeCol);
                String genre = genreCol < 0 || cur.isNull(genreCol) ? "" : cur.getString(genreCol).trim();
                String rel = relCol < 0 || cur.isNull(relCol) ? "" : cur.getString(relCol).trim();
                String meta = genre;
                if (meta.isEmpty()) {
                    // No genre line: rating and year.
                    String rating = ratingCol < 0 || cur.isNull(ratingCol) ? "" : cur.getString(ratingCol).trim();
                    try {
                        double v = Double.parseDouble(rating);
                        rating = !Double.isNaN(v) && v > 0 ? String.format(Locale.US, "%.1f", v) : "";
                    } catch (NumberFormatException e) {
                        rating = "";
                    }
                    String year = rel.length() >= 4 ? rel.substring(0, 4) : rel;
                    meta = rating.isEmpty() ? year : year.isEmpty() ? rating : rating + " · " + year;
                }
                String poster = posterCol < 0 || cur.isNull(posterCol) ? null : cur.getString(posterCol);
                if (poster == null || poster.isEmpty()) {
                    poster = thumbCol < 0 || cur.isNull(thumbCol) ? null : cur.getString(thumbCol);
                }
                Uri posterUri = posterUri(poster);
                String intent = intentCol < 0 || cur.isNull(intentCol) ? null : cur.getString(intentCol);
                h.rows++;
                Entry e = new Entry(title, meta, posterUri, posterUri == null ? null : posterUri.toString(), type, intent);
                if (type == TvContract.PreviewPrograms.TYPE_TV_SERIES
                        || type == TvContract.PreviewPrograms.TYPE_TV_EPISODE
                        || type == TvContract.PreviewPrograms.TYPE_TV_SEASON) {
                    series.add(e);
                } else {
                    movies.add(e);
                }
                if (h.rows <= 12) {
                    String rawPoster = posterCol < 0 || cur.isNull(posterCol) ? null : cur.getString(posterCol);
                    String rawThumb = thumbCol < 0 || cur.isNull(thumbCol) ? null : cur.getString(thumbCol);
                    AppLog.w("lampa row: w=" + (weightCol < 0 || cur.isNull(weightCol) ? "?" : cur.getString(weightCol))
                            + " type=" + type + " title=" + title + " meta=" + meta
                            + " poster=" + (posterUri != null ? posterUri.getScheme() : "none")
                            + " rawPoster=" + (rawPoster == null ? "null" : rawPoster.substring(0, Math.min(70, rawPoster.length())))
                            + " intent=" + (intent == null ? "null" : intent.substring(0, Math.min(60, intent.length()))));
                }
            }
        }
    }

    /** The channel's internal data: bytes holding its name ("history", "recs", ...). */
    private static String channelData(Cursor cur, int col) {
        if (col < 0 || cur.isNull(col)) return "";
        try {
            byte[] b = cur.getBlob(col);
            return b == null ? "" : new String(b, StandardCharsets.UTF_8).trim();
        } catch (RuntimeException e) {
            try {
                String s = cur.getString(col);
                return s == null ? "" : s.trim();
            } catch (RuntimeException ignored) {
                return "";
            }
        }
    }

    /**
     * Only pictures the TV may load: https (through NetPicture's checks), a provider's content URI, or Lampa's own
     * TMDB poster mirror (http://tmdbimg.bylampa.online/t/p/...): Lampa writes those over plain http, and the official
     * image host is blocked on some networks (in Russia it answers 127.0.0.1). PosterArt checks that host and path.
     */
    private static Uri posterUri(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        try {
            Uri u = Uri.parse(s.trim());
            String scheme = u.getScheme();
            if (scheme == null) return null;
            scheme = scheme.toLowerCase(Locale.ROOT);
            if ("http".equals(scheme) || "https".equals(scheme)) {
                String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                String path = u.getPath();
                if ("http".equals(scheme)) {
                    boolean lampaMirror = PosterArt.LAMPA_IMG_HOST.equals(host) && u.getUserInfo() == null
                            && u.getPort() == -1 && u.getQuery() == null && u.getFragment() == null
                            && path != null && path.startsWith("/t/p/");
                    return lampaMirror ? u : null;
                }
                return u;
            }
            return "content".equals(scheme) || "android.resource".equals(scheme) ? u : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void log(String msg) {
        if (msg.equals(lastLog)) return;
        lastLog = msg;
        AppLog.w(msg);
    }
}

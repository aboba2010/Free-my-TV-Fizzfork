package io.freemytv;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * TMDB search for the Search tab: search/multi through the public TMDB mirrors that answer where the TV's DNS blocks
 * api.themoviedb.org, with posters from Lampa's TMDB image mirror. The key is the user's (Home Settings > TMDB key)
 * or the built-in one, with the open Lampa key as the last resort. At most 12 titles come back, each with its TMDB id,
 * movie/show type, a year · rating line and a 2:3 poster. Answers are cached by query and delivered on the main thread.
 */
final class TmdbSearch {
    static final int MAX = 12;
    /** Public TMDB API mirrors (the path after the host is the same /3 API); tried in this order. */
    private static final String[] MIRRORS = {
            "https://apitmdb.cub.black/3/",
            "https://apitmdb.cubnotrip.top/3/",
            "https://apitmdb.cub.best/3/"
    };
    /** Lampa's TMDB image mirror, the one plain-http host PosterArt reads; w342 is sharp enough for the slab's cards. */
    private static final String POSTER_BASE = "http://tmdbimg.bylampa.online/t/p/w342";
    /** Lampa's open TMDB key, used only when neither the TV nor the build has one. */
    private static final String FALLBACK_KEY = "4ef0d7355d9ffb5151e987764708ce96";
    private static final Pattern POSTER_PATH = Pattern.compile("/[A-Za-z0-9_-]+\\.(jpg|jpeg|png|webp)");
    private static final int CACHE_MAX = 24;

    static final class Result {
        final int id;
        final String media, title, meta;
        final Uri poster;
        final String posterKey;

        Result(int id, String media, String title, String meta, Uri poster, String posterKey) {
            this.id = id;
            this.media = media;
            this.title = title;
            this.meta = meta;
            this.poster = poster;
            this.posterKey = posterKey;
        }
    }

    interface Callback {
        /** `results` is non-null on success (maybe empty); otherwise `error` says what went wrong. Main thread. */
        void done(List<Result> results, String error);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Map<String, List<Result>> cache = new LinkedHashMap<String, List<Result>>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Result>> eldest) {
            return size() > CACHE_MAX;
        }
    };

    private TmdbSearch() {
    }

    /** The newest search asked for: live suggestions superseded by the next query's are dropped before they run. */
    private static final AtomicLong SEQ = new AtomicLong();

    /** Searches TMDB for `query` in `language` ("ru-RU"); the callback runs on the main thread. */
    static void search(String query, String language, Callback cb) {
        final String q = query == null ? "" : query.trim();
        final String lang = language == null || language.isEmpty() ? "en-US" : language;
        final String cacheKey = lang + "|" + q.toLowerCase(Locale.ROOT);
        final long seq = SEQ.incrementAndGet();
        final List<Result> hit;
        synchronized (cache) {
            hit = q.isEmpty() ? null : cache.get(cacheKey);
        }
        if (hit != null) {
            MAIN.post(() -> cb.done(hit, null));
            return;
        }
        IO.execute(() -> {
            if (seq != SEQ.get()) return;   // a newer search was asked for: this one is already stale
            List<Result> list = null;
            String error = null;
            if (!q.isEmpty()) {
                try {
                    list = fetch(q, lang);
                } catch (IOException | JSONException | RuntimeException e) {
                    error = e.getMessage();
                    if (error == null || error.trim().isEmpty()) error = e.getClass().getSimpleName();
                }
            } else {
                list = Collections.emptyList();
            }
            final List<Result> res;
            if (list != null && !q.isEmpty()) {
                res = Collections.unmodifiableList(list);
                synchronized (cache) {
                    cache.put(cacheKey, res);
                }
            } else {
                res = list;
            }
            final String err = error;
            if (seq != SEQ.get()) return;   // superseded while fetching: its answer isn't wanted any more
            MAIN.post(() -> cb.done(res, err));
        });
    }

    private static List<Result> fetch(String q, String lang) throws IOException, JSONException {
        String key = Recs.key();
        if (key == null || key.trim().isEmpty()) key = FALLBACK_KEY;
        key = key.trim();
        String path = "search/multi?api_key=" + URLEncoder.encode(key, "UTF-8")
                + "&query=" + URLEncoder.encode(q, "UTF-8")
                + "&language=" + URLEncoder.encode(lang, "UTF-8")
                + "&include_adult=false&page=1";
        IOException last = null;
        for (String base : MIRRORS) {
            try {
                return parse(request(base + path));
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("no TMDB mirror");
    }

    private static String request(String url) throws IOException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(true);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "FreeMyTV");
            int code = c.getResponseCode();
            if (code == 401) throw new IOException("TMDB rejected the key");
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 2_000_000) throw new IOException("TMDB answer too large");
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static List<Result> parse(String body) throws IOException, JSONException {
        JSONObject root = new JSONObject(body);
        JSONArray arr = root.optJSONArray("results");
        List<Result> out = new ArrayList<>();
        if (arr == null) return out;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < arr.length() && out.size() < MAX; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String media = o.optString("media_type", "");
            if (!"movie".equals(media) && !"tv".equals(media)) continue;   // people and collections aren't titles to open
            int id = o.optInt("id", 0);
            if (id <= 0) continue;
            String title = "movie".equals(media)
                    ? o.optString("title", o.optString("original_title", ""))
                    : o.optString("name", o.optString("original_name", ""));
            title = title == null ? "" : title.trim();
            if (title.isEmpty() || !seen.add(media + ":" + id)) continue;
            String date = "movie".equals(media) ? o.optString("release_date", "") : o.optString("first_air_date", "");
            String year = date != null && date.length() >= 4 ? date.substring(0, 4) : "";
            double vote = o.optDouble("vote_average", 0);
            String rating = vote > 0 ? String.format(Locale.US, "%.1f", vote) : "";
            String meta = !year.isEmpty() && !rating.isEmpty() ? year + " · " + rating : !year.isEmpty() ? year : rating;
            String pp = o.optString("poster_path", "");
            Uri poster = null;
            String posterKey = null;
            if (pp != null && POSTER_PATH.matcher(pp).matches()) {
                posterKey = POSTER_BASE + pp;
                poster = Uri.parse(posterKey);
            }
            out.add(new Result(id, media, title, meta, poster, posterKey));
        }
        return out;
    }
}

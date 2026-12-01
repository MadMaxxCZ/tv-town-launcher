package com.nareshjagriya.tvtown;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The films of Kodi's library on this TV, over its JSON-RPC on localhost. Only the viewer's own files (this TV's
 * drives, SMB and NFS shares): nothing from add-ons, web addresses or .strm links.
 */
final class KodiLibrary {

    static final String PKG = "org.xbmc.kodi";

    static final class Movie {
        final int id, year;
        final String title;

        Movie(int id, String title, int year) {
            this.id = id;
            this.title = title;
            this.year = year;
        }
    }

    /** Kodi refused the name or password. */
    static final class Denied extends IOException {
        Denied() {
            super("401");
        }
    }

    private KodiLibrary() {
    }

    /** An allow list: anything that is not plainly a file of the viewer's is left out. */
    static boolean ownFile(String file) {
        if (file == null) return false;
        if (file.startsWith("stack://")) {   // a film in several parts: every part must pass
            for (String part : file.substring(8).split(" , ")) if (!plainFile(part)) return false;
            return true;
        }
        return plainFile(file);
    }

    private static boolean plainFile(String file) {
        String f = file.trim().toLowerCase(Locale.ROOT);
        return (f.startsWith("/") || f.startsWith("smb://") || f.startsWith("nfs://")) && !f.endsWith(".strm");
    }

    static List<Movie> parse(JSONObject result) {
        List<Movie> out = new ArrayList<>();
        JSONArray list = result.optJSONArray("movies");
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject m = list.optJSONObject(i);
            if (m == null || !ownFile(m.optString("file"))) continue;
            out.add(new Movie(m.optInt("movieid"), m.optString("title", m.optString("label")), m.optInt("year")));
        }
        return out;
    }

    static List<Movie> movies(int port, String user, String password) throws Exception {
        JSONObject params = new JSONObject()
                .put("properties", new JSONArray().put("title").put("year").put("file"))
                .put("sort", new JSONObject().put("method", "title").put("order", "ascending"));
        return parse(call(port, user, password, "VideoLibrary.GetMovies", params).getJSONObject("result"));
    }

    static void play(int port, String user, String password, int movieId) throws Exception {
        call(port, user, password, "Player.Open",
                new JSONObject().put("item", new JSONObject().put("movieid", movieId)));
    }

    private static JSONObject call(int port, String user, String password, String method, JSONObject params)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/jsonrpc").openConnection();
        try {
            c.setConnectTimeout(4000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Content-Type", "application/json");
            if (!password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                        (user + ":" + password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            }
            c.setDoOutput(true);
            JSONObject body = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method)
                    .put("params", params);
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code == 401) throw new Denied();
            if (code != 200) throw new IOException("HTTP " + code);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) bytes.write(buf, 0, n);
            }
            JSONObject reply = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            if (reply.has("error")) throw new IOException(reply.getJSONObject("error").optString("message"));
            return reply;
        } finally {
            c.disconnect();
        }
    }
}

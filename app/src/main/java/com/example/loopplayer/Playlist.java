package com.example.loopplayer;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** The saved song list, shared by the screen and the player. */
class Playlist {
    static class Track {
        final String uri, name;
        Track(String uri, String name) { this.uri = uri; this.name = name; }
    }

    static final ArrayList<Track> tracks = new ArrayList<>();
    private static boolean loaded;

    static void load(Context c) {
        if (loaded) return;
        loaded = true;
        try {
            JSONArray a = new JSONArray(prefs(c).getString("tracks", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                tracks.add(new Track(o.getString("uri"), o.getString("name")));
            }
        } catch (Exception ignored) { }
    }

    static void save(Context c) {
        JSONArray a = new JSONArray();
        try {
            for (Track t : tracks) a.put(new JSONObject().put("uri", t.uri).put("name", t.name));
        } catch (Exception ignored) { }
        prefs(c).edit().putString("tracks", a.toString()).apply();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("playlist", Context.MODE_PRIVATE);
    }
}

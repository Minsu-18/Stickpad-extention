package com.stickpad;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class WordPredictor {

    private static final String PREFS = "stickpad_word_freq";
    private static final String KEY_FREQ = "freq_json";

    // Built-in English + Hinglish core vocabulary
    public static final String[] CORE_WORDS = {
        // Short common & Hinglish words
        "hi", "ho", "ye", "ya", "ha", "na", "ki", "ko", "ke", "ka", "se", "me", "to", "in", "on", "at", "is", "it", "we", "he", "be", "do", "go", "no", "so", "ok", "or", "if", "my", "up",
        "yes", "kar", "kya", "hai", "nahi", "bhai", "yaar", "acha", "thik", "mast", "abhi", "phir", "aur", "par", "bhi", "sab", "kuch", "bahut", "thoda", "kaise", "kahan", "kab", "kyun",
        "mera", "meri", "mere", "tera", "teri", "mere", "uska", "uski", "hum", "tum", "aap", "main", "haan", "hoon", "tha", "thi", "the", "raha", "rahi", "rahe", "karna", "karo", "karta",
        "the", "and", "for", "are", "but", "not", "you", "all", "can", "had", "her", "was", "one", "our", "out", "day", "get", "has", "him", "his", "how", "man", "new", "now", "old", "see",
        "two", "way", "who", "boy", "did", "its", "let", "put", "say", "she", "too", "use", "this", "that", "with", "have", "from", "they", "know", "want", "been", "good", "much", "some",
        "time", "very", "when", "come", "here", "just", "like", "long", "make", "many", "more", "only", "over", "such", "take", "than", "them", "well", "were", "what", "will", "with", "your",
        "about", "after", "again", "could", "every", "first", "found", "great", "house", "large", "might", "never", "other", "place", "right", "shall", "small", "sound", "still", "study",
        "their", "there", "these", "thing", "think", "three", "under", "water", "where", "which", "while", "world", "would", "write", "years", "hello", "thanks", "please", "sorry", "today",
        "tomorrow", "morning", "night", "working", "better", "always", "because", "between", "should", "through", "before", "little", "school", "system", "screen", "keyboard", "tablet", "android"
    };

    private static Map<String, Integer> freqCache;

    private static Map<String, Integer> loadFreq(Context ctx) {
        if (freqCache != null) return freqCache;
        freqCache = new HashMap<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONObject obj = new JSONObject(sp.getString(KEY_FREQ, "{}"));
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                freqCache.put(k, obj.optInt(k, 1));
            }
        } catch (Exception ignored) {}
        return freqCache;
    }

    public static void recordWord(Context ctx, String word) {
        if (word == null) return;
        String clean = word.trim().toLowerCase();
        if (clean.length() < 2) return;
        Map<String, Integer> freq = loadFreq(ctx);
        freq.put(clean, freq.getOrDefault(clean, 0) + 1);
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, Integer> e : freq.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {}
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FREQ, obj.toString())
                .apply();
    }

        /**
     * Permanently saves a custom word with a boosted frequency so it
     * immediately appears at the top of typing suggestions & glide matches.
     */
    public static void addCustomWord(Context ctx, String word) {
        if (word == null) return;
        String clean = word.trim().toLowerCase();
        if (clean.length() < 2) return;
        Map<String, Integer> freq = loadFreq(ctx);
        int current = freq.getOrDefault(clean, 0);
        freq.put(clean, Math.max(current + 5, 10)); // Boost so it ranks first
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, Integer> e : freq.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {}
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FREQ, obj.toString())
                .apply();
    }


    public static List<String> getSuggestions(Context ctx, String prefix, int maxCount) {
        String p = prefix == null ? "" : prefix.trim().toLowerCase();
        Map<String, Integer> freq = loadFreq(ctx);
        List<String> matches = new ArrayList<>();

        if (!p.isEmpty()) {
            // 1. Check saved shortcuts first
            List<ShortcutManager.Shortcut> shortcuts = ShortcutManager.loadAll(ctx);
            for (ShortcutManager.Shortcut s : shortcuts) {
                if (s.label.toLowerCase().startsWith(p) || s.value.toLowerCase().startsWith(p)) {
                    if (!matches.contains(s.value)) matches.add(s.value);
                }
            }
        }

        // 2. Match user-learned + core words
        List<String> pool = new ArrayList<>(freq.keySet());
        pool.addAll(Arrays.asList(CORE_WORDS));

        List<String> wordMatches = new ArrayList<>();
        for (String w : pool) {
            String wl = w.toLowerCase();
            if ((p.isEmpty() || wl.startsWith(p)) && !wordMatches.contains(wl) && !matches.contains(wl)) {
                wordMatches.add(wl);
            }
        }

        Collections.sort(wordMatches, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                int fa = freq.getOrDefault(a, 0);
                int fb = freq.getOrDefault(b, 0);
                if (fb != fa) return fb - fa;
                return a.length() - b.length();
            }
        });

        matches.addAll(wordMatches);
        if (matches.size() > maxCount) {
            return matches.subList(0, maxCount);
        }
        return matches;
    }
}

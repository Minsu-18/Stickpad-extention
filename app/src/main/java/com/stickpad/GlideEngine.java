package com.stickpad;

import android.content.Context;
import java.util.List;

public class GlideEngine {

    /**
     * Matches a raw sequence of characters dragged across the QWERTY keyboard
     * against English + Hinglish vocabulary, tolerating noisy intermediate keys
     * and middle double letters (e.g. "h->j->i" -> "hi", "y->u->e->s" -> "yes").
     */
    public static String matchGlidePath(Context ctx, String rawSequence) {
        if (rawSequence == null || rawSequence.length() < 2) return null;
        String seq = compressDuplicates(rawSequence.toLowerCase());
        char first = seq.charAt(0);
        char last = seq.charAt(seq.length() - 1);

        List<String> candidates = WordPredictor.getSuggestions(ctx, "", 250);
        String bestWord = null;
        int bestScore = Integer.MIN_VALUE;

        for (String word : candidates) {
            if (word.length() < 2) continue;
            if (word.charAt(0) != first) continue;

            String wComp = compressDuplicates(word);
            if (wComp.charAt(wComp.length() - 1) != last) continue;

            int score = scoreSubsequence(wComp, seq);
            if (score > bestScore) {
                bestScore = score;
                bestWord = word;
            }
        }
        return bestScore >= 0 ? bestWord : null;
    }

    private static String compressDuplicates(String s) {
        StringBuilder sb = new StringBuilder();
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != prev) {
                sb.append(c);
                prev = c;
            }
        }
        return sb.toString();
    }

    private static int scoreSubsequence(String target, String path) {
        int ti = 0;
        for (int pi = 0; pi < path.length() && ti < target.length(); pi++) {
            if (path.charAt(pi) == target.charAt(ti)) {
                ti++;
            }
        }
        if (ti < target.length()) return -1;
        // Prefer tighter matches (fewer extra intermediate letters)
        int extra = path.length() - target.length();
        return 100 - (extra * 8);
    }
}

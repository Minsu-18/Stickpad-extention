package com.stickpad;

import android.content.Context;
import java.util.List;

public class GlideEngine {

    /**
     * Matches a raw sequence of characters dragged across the QWERTY keyboard
     * against English + Hinglish vocabulary, tolerating noisy intermediate keys,
     * slightly off end-keys, and middle double letters (e.g. "hji" -> "hi", "yues" -> "yes").
     */
    public static String matchGlidePath(Context ctx, String rawSequence) {
        if (rawSequence == null || rawSequence.length() < 2) return null;
        String seq = compressDuplicates(rawSequence.toLowerCase().trim());
        if (seq.length() < 2) return null;

        char first = seq.charAt(0);
        char last = seq.charAt(seq.length() - 1);

        List<String> candidates = WordPredictor.getSuggestions(ctx, "", 500);
        String bestWord = null;
        int bestScore = Integer.MIN_VALUE;

        for (String rawWord : candidates) {
            if (rawWord == null || rawWord.length() < 2) continue;
            String word = rawWord.toLowerCase();
            String wComp = compressDuplicates(word);

            // Strongly prefer matching start key; skip completely unrelated starts
            if (wComp.charAt(0) != first) continue;

            int score = 0;

            // Bonus for matching last key (no longer hard-rejected if finger slips slightly)
            if (wComp.charAt(wComp.length() - 1) == last) {
                score += 40;
            } else if (seq.length() >= 3 && wComp.charAt(wComp.length() - 1) == seq.charAt(seq.length() - 2)) {
                score += 25;
            }

            // Subsequence match score
            int subScore = scoreSubsequence(wComp, seq);
            if (subScore >= 0) {
                score += subScore;
            } else {
                // Fallback: tolerate 1 missed letter on fast swipes
                int matched = countOrderedMatches(wComp, seq);
                if (matched < wComp.length() - 1 || wComp.length() < 3) continue;
                score += (matched * 18) - Math.abs(seq.length() - wComp.length()) * 6;
            }

            // Slight preference for words whose length closely matches the swipe path
            score -= Math.abs(seq.length() - wComp.length()) * 3;

            if (score > bestScore) {
                bestScore = score;
                bestWord = rawWord;
            }
        }
        return bestScore >= 25 ? bestWord : null;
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
        int extra = path.length() - target.length();
        return 100 - (extra * 8);
    }

    private static int countOrderedMatches(String target, String path) {
        int ti = 0;
        int matched = 0;
        for (int pi = 0; pi < path.length() && ti < target.length(); pi++) {
            if (path.charAt(pi) == target.charAt(ti)) {
                matched++;
                ti++;
            }
        }
        return matched;
    }
}

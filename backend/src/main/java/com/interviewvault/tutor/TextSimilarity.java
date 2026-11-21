package com.interviewvault.tutor;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Đo độ giống chữ giữa câu hỏi AI sinh và câu đã có, để chặn câu trùng (giống cách kiểm tra đề thi). */
public final class TextSimilarity {

    private static final Set<String> STOP = Set.of("là", "gì", "và", "của", "có", "cho", "khi", "nào", "thế", "để", "trong",
        "với", "một", "các", "những", "được", "không", "này", "đó", "bạn", "the", "a", "an", "of", "in", "to", "is", "and", "or", "how", "what", "why");

    private TextSimilarity() {}

    static Set<String> tokens(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        Set<String> out = new HashSet<>();
        for (String t : n.split("[^\\p{L}\\p{N}._-]+")) {
            if (t.length() >= 2 && !STOP.contains(t)) out.add(t);
        }
        return out;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        Set<String> inter = new HashSet<>(a); inter.retainAll(b);
        Set<String> union = new HashSet<>(a); union.addAll(b);
        return (double) inter.size() / union.size();
    }

    /** Tỉ lệ từ của {@code small} có mặt trong {@code big}. */
    static double containment(Set<String> small, Set<String> big) {
        if (small.isEmpty()) return 0;
        Set<String> inter = new HashSet<>(small); inter.retainAll(big);
        return (double) inter.size() / small.size();
    }

    /**
     * Trùng khi giống câu đã hỏi gần đây (jaccard ≥ 0,55) hoặc gần như chứa trọn một tiêu đề trong ngân hàng
     * (≥ 85% từ của tiêu đề, tiêu đề có ít nhất 4 từ).
     */
    public static boolean isDuplicate(String candidate, List<String> bankTitles, List<String> recent) {
        Set<String> c = tokens(candidate);
        for (String r : recent) if (jaccard(c, tokens(r)) >= 0.55) return true;
        for (String t : bankTitles) {
            Set<String> tt = tokens(t);
            if (tt.size() >= 4 && containment(tt, c) >= 0.85) return true;
        }
        return false;
    }
}

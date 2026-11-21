package com.shopnow.ai.lab05;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Lab 05 – Ba cách tìm kiếm trên các chunk tài liệu, viết tay để thấy cơ chế:
 * (1) vector: cosine similarity, duyệt toàn bộ (exact kNN – đủ cho vài nghìn chunk);
 * (2) BM25: từ khoá, giỏi với mã, tên riêng, con số;
 * (3) hybrid: gộp hai bảng xếp hạng bằng Reciprocal Rank Fusion (RRF).
 */
public final class Retrieval {

    public record Chunk(String id, String text) {
    }

    public record Hit(Chunk chunk, double score) {
    }

    private Retrieval() {
    }

    // ---------------------------------------------------------------- vector

    public static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    public static List<Hit> vectorSearch(float[] query, List<Chunk> chunks, List<float[]> vectors, int k) {
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            hits.add(new Hit(chunks.get(i), cosine(query, vectors.get(i))));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.subList(0, Math.min(k, hits.size()));
    }

    // ---------------------------------------------------------------- BM25

    /** BM25 tối giản: k1 = 1.2, b = 0.75 (giá trị mặc định phổ biến, Elasticsearch cũng dùng). */
    public static List<Hit> bm25(String query, List<Chunk> chunks, int k) {
        Function<String, List<String>> tokenize = s -> List.of(s.toLowerCase().split("[^\\p{L}\\p{N}]+"));
        List<List<String>> docs = chunks.stream().map(c -> tokenize.apply(c.text())).toList();
        double avgLen = docs.stream().mapToInt(List::size).average().orElse(1);
        Map<String, Integer> df = new HashMap<>();
        docs.forEach(d -> d.stream().distinct().forEach(t -> df.merge(t, 1, Integer::sum)));

        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) {
            List<String> doc = docs.get(i);
            double score = 0;
            for (String term : tokenize.apply(query)) {
                long tf = doc.stream().filter(term::equals).count();
                if (tf == 0) {
                    continue;
                }
                int n = df.getOrDefault(term, 0);
                double idf = Math.log(1 + (chunks.size() - n + 0.5) / (n + 0.5));
                score += idf * tf * 2.2 / (tf + 1.2 * (1 - 0.75 + 0.75 * doc.size() / avgLen));
            }
            if (score > 0) {
                hits.add(new Hit(chunks.get(i), score));
            }
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.subList(0, Math.min(k, hits.size()));
    }

    // ---------------------------------------------------------------- hybrid

    /** RRF: điểm = tổng 1/(60 + hạng) qua các bảng xếp hạng; không cần chuẩn hoá điểm giữa hai thang khác nhau. */
    public static List<Hit> reciprocalRankFusion(List<List<Hit>> rankings, int k) {
        Map<String, Hit> best = new LinkedHashMap<>();
        Map<String, Double> fused = new HashMap<>();
        for (List<Hit> ranking : rankings) {
            for (int rank = 0; rank < ranking.size(); rank++) {
                Hit h = ranking.get(rank);
                fused.merge(h.chunk().id(), 1.0 / (60 + rank + 1), Double::sum);
                best.putIfAbsent(h.chunk().id(), h);
            }
        }
        return fused.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(k)
                .map(e -> new Hit(best.get(e.getKey()).chunk(), e.getValue()))
                .toList();
    }
}

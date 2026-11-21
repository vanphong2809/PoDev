package com.shopnow.ai.lab05;

import com.shopnow.ai.lab05.VoyageEmbedder.InputType;

import java.util.List;

/**
 * Lab 05 – Nhìn tận mắt "ý nghĩa thành khoảng cách": câu cùng ý nhưng khác chữ có cosine cao,
 * câu chung chữ nhưng khác ý có cosine thấp hơn.
 *
 * <p>Chạy: VOYAGE_API_KEY=... mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab05.SimilarityDemo
 */
public class SimilarityDemo {

    public static void main(String[] args) {
        List<String> sentences = List.of(
                "Đơn hàng của tôi giao trễ ba ngày rồi",
                "Hàng mãi chưa tới, shop giao chậm quá",
                "My order is three days late",
                "Tôi không cần giao hàng nhanh, chỉ cần đúng màu",
                "Làm sao để đổi mật khẩu tài khoản?");

        VoyageEmbedder embedder = new VoyageEmbedder("voyage-4");
        List<float[]> v = embedder.embed(sentences, InputType.document);
        System.out.println("Số chiều của vector: " + v.get(0).length);

        for (int i = 0; i < sentences.size(); i++) {
            for (int j = i + 1; j < sentences.size(); j++) {
                System.out.printf("%.3f  %s  <->  %s%n",
                        Retrieval.cosine(v.get(i), v.get(j)), sentences.get(i), sentences.get(j));
            }
        }
    }
}

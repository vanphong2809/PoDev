package com.shopnow.ai.lab05;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.shopnow.ai.common.Llm;
import com.shopnow.ai.common.Policies;
import com.shopnow.ai.lab05.Retrieval.Chunk;
import com.shopnow.ai.lab05.Retrieval.Hit;
import com.shopnow.ai.lab05.VoyageEmbedder.InputType;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Lab 05 – RAG trọn vẹn trên chính sách ShopNow: nạp (chunk + embedding) → truy vấn (hybrid + RRF)
 * → sinh câu trả lời có trích dẫn → kiểm tra trích dẫn bằng code.
 *
 * <p>Chạy: VOYAGE_API_KEY=... mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab05.PolicyRag
 */
public class PolicyRag {

    static final String SYSTEM = """
            Bạn là trợ lý CSKH của ShopNow. Chỉ trả lời dựa trên các tài liệu trong thẻ <document>.
            Sau mỗi ý, ghi mã tài liệu đã dùng trong ngoặc vuông, ví dụ [doi-tra#phí-kiểm-định-hàng-điện-tử].
            Nếu tài liệu không đủ để trả lời, nói: "Mình chưa có thông tin này, mình chuyển bạn tới nhân viên hỗ trợ."
            """;

    private final VoyageEmbedder embedder = new VoyageEmbedder("voyage-4");
    private final List<Chunk> chunks;
    private final List<float[]> vectors;

    /** Giai đoạn nạp: chạy một lần khi tài liệu thay đổi (thực tế: job nền, lưu vào pgvector). */
    public PolicyRag() {
        // Mỗi chunk = một mục chính sách, kèm "đầu đề ngữ cảnh" (tên tài liệu + tên mục) để chunk tự đứng được
        this.chunks = Policies.sections().stream()
                .map(s -> new Chunk(s.id(), s.docTitle() + " > " + s.heading() + "\n" + s.text()))
                .toList();
        this.vectors = embedder.embed(chunks.stream().map(Chunk::text).toList(), InputType.document);
        System.out.println("Đã nạp " + chunks.size() + " chunk");
    }

    /** Giai đoạn truy vấn: tìm kiếm lai rồi gộp bằng RRF. */
    public List<Hit> retrieve(String question, int k) {
        float[] q = embedder.embed(List.of(question), InputType.query).get(0);
        List<Hit> semantic = Retrieval.vectorSearch(q, chunks, vectors, 8);
        List<Hit> keyword = Retrieval.bm25(question, chunks, 8);
        return Retrieval.reciprocalRankFusion(List.of(semantic, keyword), k);
    }

    public String answer(String question) {
        List<Hit> hits = retrieve(question, 4);
        String documents = hits.stream()
                .map(h -> "<document id=\"" + h.chunk().id() + "\">\n" + h.chunk().text() + "\n</document>")
                .collect(Collectors.joining("\n"));

        Message response = Llm.client().messages().create(MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(2048L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                // tài liệu đặt trước, câu hỏi đặt cuối
                .addUserMessage(documents + "\n\n<question>" + question + "</question>")
                .build());
        String text = Llm.text(response);

        // Kiểm tra trích dẫn: mọi mã trong [] phải là chunk đã đưa cho model
        Set<String> given = hits.stream().map(h -> h.chunk().id()).collect(Collectors.toSet());
        Matcher m = Pattern.compile("\\[([^\\]]+)]").matcher(text);
        while (m.find()) {
            if (!given.contains(m.group(1))) {
                System.err.println("  CẢNH BÁO: trích dẫn không có trong tài liệu đã cung cấp: " + m.group(1));
            }
        }
        System.out.println("  [chunk đã dùng: " + given + "]");
        return text;
    }

    public static void main(String[] args) {
        PolicyRag rag = new PolicyRag();
        for (String q : List.of(
                "Tai nghe mua tuần trước bị rè, đổi được không, có mất phí gì không?",
                "Đơn giao trễ 4 ngày thì tôi được gì?",
                "Hoàn tiền về thẻ tín dụng mất bao lâu?",
                "ShopNow có giao hàng sang Lào không?")) {        // câu không có trong tài liệu
            System.out.println("\nHỏi: " + q);
            System.out.println(rag.answer(q));
        }
    }
}

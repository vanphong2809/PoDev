package com.shopnow.ai.lab02;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.InternalServerException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.shopnow.ai.common.Llm;

import java.util.Optional;

/**
 * Lab 02 – Gọi LLM an toàn trong một service: phân biệt lỗi nên thử lại và lỗi phải sửa code,
 * và luôn kiểm tra stop_reason trước khi tin vào nội dung trả về.
 *
 * <p>SDK đã tự retry (408, 409, 429, 5xx, lỗi mạng) với backoff; code ở đây xử lý khi đã hết lượt retry.
 */
public class SafeLlmCall {

    /** Kết quả rỗng nghĩa là "không có câu trả lời dùng được": gọi nơi khác xử lý dự phòng. */
    public static Optional<String> summarize(String ticket) {
        MessageCreateParams params = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(1024L)
                .system("Tóm tắt ticket CSKH trong 1 câu tiếng Việt.")
                .addUserMessage(ticket)
                .build();
        try {
            Message response = Llm.client().messages().create(params);
            StopReason reason = response.stopReason().orElse(null);
            if (StopReason.MAX_TOKENS.equals(reason)) {
                // bị cắt giữa chừng: câu trả lời không trọn vẹn, không dùng
                System.err.println("Câu trả lời bị cắt do max_tokens");
                return Optional.empty();
            }
            if (StopReason.REFUSAL.equals(reason)) {
                System.err.println("Model từ chối yêu cầu");
                return Optional.empty();
            }
            return Optional.of(Llm.text(response));
        } catch (BadRequestException e) {
            // 400: request sai (tham số, model không hỗ trợ tính năng...) – lỗi của code, retry vô ích
            throw new IllegalStateException("Request không hợp lệ: " + e.getMessage(), e);
        } catch (UnauthorizedException e) {
            // 401: sai hoặc thiếu API key – báo động cho người vận hành
            throw new IllegalStateException("API key không hợp lệ", e);
        } catch (RateLimitException | InternalServerException e) {
            // 429 / 5xx sau khi SDK đã retry: quá tải – trả rỗng để luồng nghiệp vụ dùng phương án dự phòng
            System.err.println("LLM tạm thời không phục vụ được: " + e.getMessage());
            return Optional.empty();
        } catch (AnthropicServiceException e) {
            // các mã HTTP khác
            System.err.println("Lỗi API " + e.statusCode() + ": " + e.getMessage());
            return Optional.empty();
        } catch (AnthropicIoException e) {
            // lỗi mạng trước khi có response
            System.err.println("Lỗi mạng: " + e.getMessage());
            return Optional.empty();
        }
    }

    public static void main(String[] args) {
        System.out.println(summarize("Shop giao nhầm màu áo, tôi đặt xanh mà nhận đỏ, muốn đổi.")
                .orElse("(chuyển ticket cho nhân viên tóm tắt)"));
    }
}

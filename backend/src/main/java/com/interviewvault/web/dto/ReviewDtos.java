package com.interviewvault.web.dto;

import com.interviewvault.srs.Grade;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ReviewDtos {

    private ReviewDtos() {}

    /** kind: DUE (đến hạn ôn) | NEW (chưa học). */
    public record ReviewCard(String kind, Instant dueAt, ContentDtos.QuestionDetail question) {}

    public record ReviewQueue(long dueCount, long newCount, List<ReviewCard> cards) {}

    public record GradeRequest(
        @NotNull Grade grade,
        @Min(0) @Max(7200) Integer durationSeconds,
        /** Phiên ôn tập đang chạy (tuỳ chọn): có thì cập nhật tiến độ phiên. */
        UUID sessionId) {}

    /** Khoảng ôn dự kiến (giây kể từ bây giờ) cho từng mức tự chấm nếu người dùng chấm ngay lúc này. */
    public record GradePreview(long forgotSeconds, long hardSeconds, long goodSeconds, long easySeconds) {}

    public record StartSessionRequest(String topic) {}

    /** Phiên ôn tập: `id` null và `total` 0 nếu không có thẻ nào cần ôn. `cards` là các thẻ còn lại. */
    public record ReviewSessionView(
        UUID id, int total, int answered, int forgot, int hard, int good, int easy, List<ReviewCard> cards) {}

    public record GradeResult(String questionId, Instant nextDueAt, int intervalDays, String mastery) {}
}

package com.interviewvault.web.dto;

import com.interviewvault.web.dto.AdminDtos.UserRow;
import com.interviewvault.web.dto.UserDtos.DashboardResponse;
import com.interviewvault.web.dto.UserDtos.ProgressSummary;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** DTO lịch sử hoạt động (docs/USER_ACTIVITY_PLAN.md). */
public final class ActivityDtos {

    private ActivityDtos() {}

    /** Người học gửi khi xem kết quả một lần làm trắc nghiệm. */
    public record QuizAttemptRequest(@NotBlank @Size(max = 40) String topic,
                                     @Size(max = 20) String level,
                                     @Min(1) @Max(200) int total,
                                     @Min(0) @Max(200) int correct,
                                     @Min(0) @Max(86400) Integer durationSeconds) {}

    /** Đầu trang Hoạt động: dòng người dùng như ở danh sách, thêm mục tiêu ngày và ngày phỏng vấn. */
    public record UserDetail(UserRow user, int dailyGoalMinutes, LocalDate interviewDate, boolean canViewActivity) {}

    public record DayStudy(LocalDate date, long studySeconds, long reviews) {}

    /** Kết quả gần nhất của bài thi hoặc phỏng vấn thử. */
    public record LastResult(String title, String result, Instant at) {}

    /** Số liệu giống trang chủ của người được xem, tính theo giờ Việt Nam. */
    public record UserOverview(DashboardResponse dashboard, ProgressSummary progress, List<DayStudy> last14Days,
                               LastResult lastExam, LastResult lastMock) {}

    /**
     * Một dòng nhật ký hoạt động. `type`: REVIEW | ARTICLE | EXAM | MOCK | TUTOR | QUIZ | LOGIN.
     * `title` và `result` là câu tiếng Việt đã ghép sẵn để hiển thị.
     */
    public record ActivityItem(String type, Instant at, String title, String result) {}
}

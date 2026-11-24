package com.interviewvault.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.interviewvault.common.ApiException;
import com.interviewvault.common.PageResponse;
import com.interviewvault.web.dto.ActivityDtos.ActivityItem;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ActivityLogicTest {

    private static ActivityItem at(String iso, String type) {
        return new ActivityItem(type, Instant.parse(iso), type, "");
    }

    @Test
    void activityIsNewestFirstAndPaginated() {
        List<ActivityItem> items = List.of(at("2026-11-20T10:00:00Z", "QUIZ"), at("2026-11-23T10:00:00Z", "LOGIN"),
            at("2026-11-22T10:00:00Z", "REVIEW"), at("2026-11-21T10:00:00Z", "EXAM"), at("2026-11-19T10:00:00Z", "MOCK"));
        PageResponse<ActivityItem> p0 = UserActivityService.paginate(items, 0, 2);
        assertThat(p0.items()).extracting(ActivityItem::type).containsExactly("LOGIN", "REVIEW");
        assertThat(p0.totalItems()).isEqualTo(5);
        assertThat(p0.totalPages()).isEqualTo(3);
        assertThat(UserActivityService.paginate(items, 2, 2).items()).extracting(ActivityItem::type).containsExactly("MOCK");
        assertThat(UserActivityService.paginate(items, 9, 2).items()).isEmpty();
    }

    @Test
    void textHelpers() {
        assertThat(UserActivityService.grades(4, 7, 15, 5)).isEqualTo("Quên 4 · Mơ hồ 7 · Nhớ 15 · Thành thạo 5");
        assertThat(UserActivityService.minutesOf(25)).isEqualTo("1 phút");
        assertThat(UserActivityService.minutesOf(14 * 60 + 10)).isEqualTo("14 phút");
    }

    @Test
    void loginDeviceSummary() {
        assertThat(LoginHistory.summarize("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"))
            .isEqualTo("Chrome · macOS");
        assertThat(LoginHistory.summarize("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 Mobile/15E148 Safari/604.1"))
            .isEqualTo("Safari · iOS");
        assertThat(LoginHistory.summarize("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36 Edg/131.0"))
            .isEqualTo("Edge · Windows");
        assertThat(LoginHistory.summarize(null)).isEqualTo("Không rõ thiết bị");
        assertThat(LoginHistory.clientOf("Mobile")).isEqualTo("mobile");
        assertThat(LoginHistory.clientOf(null)).isEqualTo("web");
    }

    @Test
    void quizResultMustBeConsistent() {
        QuizAttemptService.validate(20, 16, 540);
        QuizAttemptService.validate(1, 0, null);
        assertThatThrownBy(() -> QuizAttemptService.validate(0, 0, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> QuizAttemptService.validate(10, 11, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> QuizAttemptService.validate(201, 5, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> QuizAttemptService.validate(10, 5, -1)).isInstanceOf(ApiException.class);
    }
}

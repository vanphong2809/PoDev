package com.interviewvault.web;

import com.interviewvault.service.BookmarkService;
import com.interviewvault.service.DashboardService;
import com.interviewvault.service.ProgressService;
import com.interviewvault.web.dto.UserDtos.ArticleProgressRequest;
import com.interviewvault.web.dto.UserDtos.BookmarkItem;
import com.interviewvault.web.dto.UserDtos.DashboardResponse;
import com.interviewvault.web.dto.UserDtos.GoalsRequest;
import com.interviewvault.web.dto.UserDtos.ProgressSummary;
import com.interviewvault.web.dto.UserDtos.StudyTimeRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dữ liệu cá nhân: tiến độ, bookmark, đánh dấu đã đọc. */
@RestController
@RequestMapping("/api")
public class MeController {

    private final ProgressService progress;
    private final BookmarkService bookmarks;
    private final DashboardService dashboard;

    public MeController(ProgressService progress, BookmarkService bookmarks, DashboardService dashboard) {
        this.progress = progress;
        this.bookmarks = bookmarks;
        this.dashboard = dashboard;
    }

    @PreAuthorize("@perm.has('progress.view')")
    @GetMapping("/me/progress")
    public ProgressSummary progress(
            @RequestParam(required = false) String tz,
            @RequestHeader(value = "X-Timezone", required = false) String tzHeader,
            @AuthenticationPrincipal Jwt jwt) {
        return progress.summary(CurrentUser.id(jwt), tz != null ? tz : tzHeader);
    }

    @PreAuthorize("@perm.has('dashboard.view')")
    @GetMapping("/me/dashboard")
    public DashboardResponse dashboard(
            @RequestParam(required = false) String tz,
            @RequestHeader(value = "X-Timezone", required = false) String tzHeader,
            @AuthenticationPrincipal Jwt jwt) {
        return dashboard.dashboard(CurrentUser.id(jwt), tz != null ? tz : tzHeader);
    }

    /** Client gửi nhịp (≤ 120 giây mỗi lần) khi người dùng thực sự đang học để cộng vào thời gian học hôm nay. */
    @PreAuthorize("@perm.has('dashboard.goal')")
    @PostMapping("/me/study-time")
    public ResponseEntity<Void> studyTime(@Valid @RequestBody StudyTimeRequest req,
                                          @RequestHeader(value = "X-Timezone", required = false) String tzHeader,
                                          @AuthenticationPrincipal Jwt jwt) {
        dashboard.addStudyTime(CurrentUser.id(jwt), req.seconds(), tzHeader);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('dashboard.goal')")
    @PutMapping("/me/goals")
    public ResponseEntity<Void> goals(@Valid @RequestBody GoalsRequest req, @AuthenticationPrincipal Jwt jwt) {
        dashboard.updateGoals(CurrentUser.id(jwt), req.dailyGoalMinutes(), req.interviewDate());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('articles.track')")
    @PutMapping("/articles/{slug}/progress")
    public ResponseEntity<Void> articleProgress(@PathVariable String slug, @Valid @RequestBody ArticleProgressRequest req,
                                                @AuthenticationPrincipal Jwt jwt) {
        dashboard.saveArticleProgress(CurrentUser.id(jwt), slug, req.percent());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('saved.view')")
    @GetMapping("/me/bookmarks")
    public List<BookmarkItem> bookmarks(@AuthenticationPrincipal Jwt jwt) {
        return bookmarks.list(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has(#type == 'question' ? 'questions.save' : 'articles.save')")
    @PutMapping("/me/bookmarks/{type}/{id}")
    public ResponseEntity<Void> addBookmark(@PathVariable String type, @PathVariable String id,
                                            @AuthenticationPrincipal Jwt jwt) {
        bookmarks.add(CurrentUser.id(jwt), type, id);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has(#type == 'question' ? 'questions.save' : 'articles.save')")
    @DeleteMapping("/me/bookmarks/{type}/{id}")
    public ResponseEntity<Void> removeBookmark(@PathVariable String type, @PathVariable String id,
                                               @AuthenticationPrincipal Jwt jwt) {
        bookmarks.remove(CurrentUser.id(jwt), type, id);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('articles.track')")
    @PostMapping("/articles/{slug}/read")
    public ResponseEntity<Void> markRead(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        progress.markArticleRead(CurrentUser.id(jwt), slug);
        return ResponseEntity.noContent().build();
    }
}

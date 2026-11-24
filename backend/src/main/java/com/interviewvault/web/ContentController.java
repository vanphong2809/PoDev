package com.interviewvault.web;

import com.interviewvault.activity.QuizAttemptService;
import com.interviewvault.common.PageResponse;
import com.interviewvault.web.dto.ActivityDtos.QuizAttemptRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import com.interviewvault.security.PermissionChecker;
import com.interviewvault.service.ContentQueryService;
import com.interviewvault.service.TopicHubService;
import com.interviewvault.web.dto.ContentDtos.ArticleDetail;
import com.interviewvault.web.dto.ContentDtos.ArticleSummary;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.ContentDtos.QuestionPosition;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import com.interviewvault.web.dto.ContentDtos.QuizQuestionDto;
import com.interviewvault.web.dto.ContentDtos.SearchResult;
import com.interviewvault.web.dto.ContentDtos.TagCount;
import com.interviewvault.web.dto.ContentDtos.TopicHub;
import com.interviewvault.web.dto.ContentDtos.TopicInfo;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Nội dung. Khách gọi được khi vai trò GUEST có quyền tương ứng; nếu request có Bearer token hợp lệ thì kèm
 * trạng thái cá nhân (`state`).
 */
@RestController
@RequestMapping("/api")
public class ContentController {

    private final ContentQueryService content;
    private final TopicHubService topicHub;
    private final PermissionChecker perm;
    private final QuizAttemptService quizAttempts;

    public ContentController(ContentQueryService content, TopicHubService topicHub, PermissionChecker perm,
                             QuizAttemptService quizAttempts) {
        this.content = content;
        this.topicHub = topicHub;
        this.perm = perm;
        this.quizAttempts = quizAttempts;
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/topics")
    public List<TopicInfo> topics() {
        return content.topics();
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/topics/{slug}/hub")
    public TopicHub topicHub(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        return topicHub.hub(slug, CurrentUser.idOrNull(jwt));
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/articles")
    public PageResponse<ArticleSummary> articles(
            @RequestParam(required = false) String topic,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String readTime,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return content.articles(topic, level, q, readTime, tag, sort, page, size, CurrentUser.idOrNull(jwt));
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/articles/tags")
    public List<TagCount> articleTags(@RequestParam(required = false) String topic,
                                      @RequestParam(defaultValue = "12") int limit) {
        return content.popularTags(topic, limit);
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/articles/{slug}")
    public ArticleDetail article(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        return content.article(slug, CurrentUser.idOrNull(jwt));
    }

    @PreAuthorize("@perm.has('questions.view')")
    @GetMapping("/questions")
    public PageResponse<QuestionSummary> questions(
            @RequestParam(required = false) String topic,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) Boolean frequent,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String article,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal Jwt jwt) {
        return content.questions(topic, level, frequent, q, article, status, sort, page, size, CurrentUser.idOrNull(jwt));
    }

    @PreAuthorize("@perm.has('questions.view')")
    @GetMapping("/questions/{id}")
    public QuestionDetail question(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        QuestionDetail d = content.question(id, CurrentUser.idOrNull(jwt));
        // Thiếu quyền "Xem đáp án mẫu" thì chỉ trả đề bài, không trả đáp án.
        return perm.has("questions.answer") ? d : d.withoutAnswer();
    }

    @PreAuthorize("@perm.has('questions.view')")
    @GetMapping("/questions/{id}/position")
    public QuestionPosition questionPosition(@PathVariable String id) {
        return content.questionPosition(id);
    }

    @PreAuthorize("@perm.has('quiz.take')")
    @GetMapping("/quizzes")
    public List<QuizQuestionDto> quizzes(
            @RequestParam String topic,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String type) {
        return content.quizzes(topic, level, type);
    }

    /** Lưu kết quả một lần làm trắc nghiệm (cần đăng nhập; khách làm được nhưng không lưu). 204. */
    @PreAuthorize("@perm.has('quiz.take')")
    @PostMapping("/quizzes/attempts")
    public ResponseEntity<Void> quizAttempt(@Valid @RequestBody QuizAttemptRequest req, @AuthenticationPrincipal Jwt jwt) {
        quizAttempts.record(CurrentUser.id(jwt), req.topic(), req.level(), req.total(), req.correct(), req.durationSeconds());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('articles.read')")
    @GetMapping("/search")
    public SearchResult search(@RequestParam String q, @AuthenticationPrincipal Jwt jwt) {
        return content.search(q, CurrentUser.idOrNull(jwt));
    }
}

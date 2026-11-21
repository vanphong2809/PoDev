package com.interviewvault.web;

import com.interviewvault.common.PageResponse;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Nội dung công khai. Nếu request có Bearer token hợp lệ thì kèm trạng thái cá nhân (`state`). */
@RestController
@RequestMapping("/api")
public class ContentController {

    private final ContentQueryService content;
    private final TopicHubService topicHub;

    public ContentController(ContentQueryService content, TopicHubService topicHub) {
        this.content = content;
        this.topicHub = topicHub;
    }

    @GetMapping("/topics")
    public List<TopicInfo> topics() {
        return content.topics();
    }

    @GetMapping("/topics/{slug}/hub")
    public TopicHub topicHub(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        return topicHub.hub(slug, CurrentUser.idOrNull(jwt));
    }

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

    @GetMapping("/articles/tags")
    public List<TagCount> articleTags(@RequestParam(required = false) String topic,
                                      @RequestParam(defaultValue = "12") int limit) {
        return content.popularTags(topic, limit);
    }

    @GetMapping("/articles/{slug}")
    public ArticleDetail article(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        return content.article(slug, CurrentUser.idOrNull(jwt));
    }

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

    @GetMapping("/questions/{id}")
    public QuestionDetail question(@PathVariable String id, @AuthenticationPrincipal Jwt jwt) {
        return content.question(id, CurrentUser.idOrNull(jwt));
    }

    @GetMapping("/questions/{id}/position")
    public QuestionPosition questionPosition(@PathVariable String id) {
        return content.questionPosition(id);
    }

    @GetMapping("/quizzes")
    public List<QuizQuestionDto> quizzes(
            @RequestParam String topic,
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String type) {
        return content.quizzes(topic, level, type);
    }

    @GetMapping("/search")
    public SearchResult search(@RequestParam String q, @AuthenticationPrincipal Jwt jwt) {
        return content.search(q, CurrentUser.idOrNull(jwt));
    }
}

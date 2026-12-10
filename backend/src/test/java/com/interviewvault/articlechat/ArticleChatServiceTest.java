package com.interviewvault.articlechat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.interviewvault.common.ApiException;
import com.interviewvault.content.ParsedArticle;
import com.interviewvault.domain.Article;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.tutor.AiException;
import com.interviewvault.tutor.TutorService;
import com.interviewvault.web.dto.ArticleChatDtos.AskRequest;
import com.interviewvault.web.dto.ArticleChatDtos.AskResponse;
import com.interviewvault.web.dto.ArticleChatDtos.HistoryItem;
import com.interviewvault.web.dto.TutorDtos.QuotaView;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class ArticleChatServiceTest {

    private final UUID user = UUID.randomUUID();
    private final ArticleRepository articles = mock(ArticleRepository.class);
    private final ArticleChatUsageRepository usages = mock(ArticleChatUsageRepository.class);
    private final TutorService tutor = mock(TutorService.class);
    private final List<String> calls = new ArrayList<>();
    private final List<Object> script = new ArrayList<>();
    private ArticleChatService service;

    private final ArticleChatAi ai = new ArticleChatAi() {
        @Override
        public ChatReply reply(String model, String system, List<ChatTurn> turns, boolean webSearch) {
            calls.add(model + (webSearch ? "+web" : ""));
            Object next = script.remove(0);
            if (next instanceof AiException e) throw e;
            return new ChatReply((String) next, 1, 1, List.of());
        }

        @Override
        public boolean isConfigured() {
            return true;
        }
    };

    @BeforeEach
    void setUp() {
        ArticleChatProperties props = new ArticleChatProperties(
            List.of(new ArticleChatProperties.Model("a", "A", ""), new ArticleChatProperties.Model("lite", "Lite", "")),
            "a", "lite", Duration.ofSeconds(5), 12, 1000, true);
        Article art = mock(Article.class);
        when(art.getId()).thenReturn("art-1");
        when(art.getTitle()).thenReturn("Kafka");
        when(art.getTopic()).thenReturn("kafka");
        when(art.getLevel()).thenReturn("junior");
        when(art.getSummary()).thenReturn("Tóm tắt");
        when(art.getBodyMd()).thenReturn("## Mục 1\nNội dung");
        when(articles.findBySlug("kafka")).thenReturn(Optional.of(art));
        when(tutor.quota(any())).thenReturn(new QuotaView(1, 100, 99));
        service = new ArticleChatService(articles, usages, tutor, ai, props, Clock.systemUTC(), mock(PlatformTransactionManager.class));
    }

    private AskRequest ask(String model, boolean web) {
        return new AskRequest("Kafka là gì?", model, List.of(), web);
    }

    @Test
    void answersWithChosenModel() {
        script.add("đáp");
        AskResponse r = service.ask(user, "kafka", ask("a", false));
        assertThat(r.answer()).isEqualTo("đáp");
        assertThat(r.model()).isEqualTo("a");
        assertThat(r.usedFallback()).isFalse();
        assertThat(calls).containsExactly("a");
    }

    @Test
    void searchFailureRetriesWithoutSearchThenFallback() {
        script.add(new AiException(AiException.Kind.OUT_OF_QUOTA, "quota"));
        script.add(new AiException(AiException.Kind.RETRYABLE, "503"));
        script.add("đáp dự phòng");
        AskResponse r = service.ask(user, "kafka", ask("a", true));
        assertThat(calls).containsExactly("a+web", "a", "lite");
        assertThat(r.model()).isEqualTo("lite");
        assertThat(r.requestedModel()).isEqualTo("a");
        assertThat(r.usedFallback()).isTrue();
        assertThat(r.webSearch()).isFalse();
    }

    @Test
    void choosingFallbackModelRetriesItWhenBusy() {
        script.add(new AiException(AiException.Kind.RETRYABLE, "503"));
        script.add("đáp lần 2");
        AskResponse r = service.ask(user, "kafka", ask("lite", false));
        assertThat(calls).containsExactly("lite", "lite");
        assertThat(r.usedFallback()).isFalse();
    }

    @Test
    void refusedIsNotRetried() {
        script.add(new AiException(AiException.Kind.REFUSED, "safety"));
        assertThatThrownBy(() -> service.ask(user, "kafka", ask("a", false))).isInstanceOf(ApiException.class);
        assertThat(calls).containsExactly("a");
    }

    @Test
    void rejectsUnknownModelAndEmptyQuota() {
        assertThatThrownBy(() -> service.ask(user, "kafka", ask("gpt", false))).isInstanceOf(ApiException.class);
        when(tutor.quota(any())).thenReturn(new QuotaView(100, 100, 0));
        assertThatThrownBy(() -> service.ask(user, "kafka", ask("a", false))).isInstanceOf(ApiException.class);
        assertThat(calls).isEmpty();
    }

    @Test
    void historyKeepsRecentTurnsStartingWithUser() {
        List<HistoryItem> h = List.of(new HistoryItem("user", "q1"), new HistoryItem("model", "a1"),
            new HistoryItem("user", "q2"), new HistoryItem("model", "a2"));
        List<ChatTurn> t = ArticleChatService.turns(h, "q3", 3);
        assertThat(t).extracting(ChatTurn::text).containsExactly("q2", "a2", "q3");
        assertThat(t.get(0).role()).isEqualTo("user");
    }

    @Test
    void systemPromptContainsWholeArticle() {
        Article a = new Article("x");
        a.applyFrom(new ParsedArticle("x", "slug", "Tiêu đề bài", "Tóm tắt", "kafka", "Sub", "junior", 1, 5,
            List.of("t"), java.time.LocalDate.now(), List.of(), List.of(), "## A\nThân bài đầy đủ", List.of("Ý chính"), "h"), java.time.Instant.now());
        String s = ArticleChatPrompts.system(a, false);
        assertThat(s).contains("Tiêu đề: Tiêu đề bài", "Thân bài đầy đủ", "- Ý chính", "<article>", "Bổ sung ngoài bài");
        assertThat(s).doesNotContain("Google Search");
    }
}

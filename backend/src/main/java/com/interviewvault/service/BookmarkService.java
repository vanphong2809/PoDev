package com.interviewvault.service;

import com.interviewvault.common.ApiException;
import com.interviewvault.domain.Article;
import com.interviewvault.domain.Bookmark;
import com.interviewvault.domain.Question;
import com.interviewvault.repo.ArticleRepository;
import com.interviewvault.repo.BookmarkRepository;
import com.interviewvault.repo.QuestionRepository;
import com.interviewvault.web.dto.UserDtos.BookmarkItem;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BookmarkService {

    private static final Set<String> TYPES = Set.of(Bookmark.ARTICLE, Bookmark.QUESTION);

    private final BookmarkRepository bookmarks;
    private final ArticleRepository articles;
    private final QuestionRepository questions;
    private final Clock clock;

    public BookmarkService(BookmarkRepository bookmarks, ArticleRepository articles,
                           QuestionRepository questions, Clock clock) {
        this.bookmarks = bookmarks;
        this.articles = articles;
        this.questions = questions;
        this.clock = clock;
    }

    @Transactional
    public void add(UUID userId, String type, String itemId) {
        requireType(type);
        boolean exists = Bookmark.ARTICLE.equals(type) ? articles.existsById(itemId) : questions.existsById(itemId);
        if (!exists) {
            throw ApiException.notFound("Không tìm thấy nội dung để đánh dấu");
        }
        if (bookmarks.findByUserIdAndItemTypeAndItemId(userId, type, itemId).isEmpty()) {
            bookmarks.save(new Bookmark(userId, type, itemId, clock.instant()));
        }
    }

    @Transactional
    public void remove(UUID userId, String type, String itemId) {
        requireType(type);
        bookmarks.findByUserIdAndItemTypeAndItemId(userId, type, itemId).ifPresent(bookmarks::delete);
    }

    @Transactional(readOnly = true)
    public List<BookmarkItem> list(UUID userId) {
        List<Bookmark> all = bookmarks.findByUserIdOrderByCreatedAtDesc(userId);
        List<String> articleIds = idsOf(all, Bookmark.ARTICLE);
        List<String> questionIds = idsOf(all, Bookmark.QUESTION);
        Map<String, Article> articleById = articleIds.isEmpty() ? Map.of()
            : articles.findByIdIn(articleIds).stream().collect(Collectors.toMap(Article::getId, a -> a));
        Map<String, Question> questionById = questionIds.isEmpty() ? Map.of()
            : questions.findByIdIn(questionIds).stream().collect(Collectors.toMap(Question::getId, q -> q));

        List<BookmarkItem> out = new ArrayList<>();
        for (Bookmark b : all) {
            if (Bookmark.ARTICLE.equals(b.getItemType())) {
                Article a = articleById.get(b.getItemId());
                if (a != null) {
                    out.add(new BookmarkItem("article", a.getId(), a.getTitle(), a.getTopic(), a.getLevel(),
                        a.getSlug(), b.getCreatedAt()));
                }
            } else {
                Question q = questionById.get(b.getItemId());
                if (q != null) {
                    out.add(new BookmarkItem("question", q.getId(), q.getTitle(), q.getTopic(), q.getLevel(),
                        null, b.getCreatedAt()));
                }
            }
        }
        return out;
    }

    private static List<String> idsOf(List<Bookmark> all, String type) {
        return all.stream().filter(b -> type.equals(b.getItemType())).map(Bookmark::getItemId).toList();
    }

    private static void requireType(String type) {
        if (!TYPES.contains(type)) {
            throw ApiException.badRequest("type phải là 'article' hoặc 'question'");
        }
    }
}

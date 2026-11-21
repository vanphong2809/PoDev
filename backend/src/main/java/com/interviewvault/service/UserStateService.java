package com.interviewvault.service;

import com.interviewvault.domain.ArticleRead;
import com.interviewvault.domain.Bookmark;
import com.interviewvault.domain.UserQuestionProgress;
import com.interviewvault.repo.ArticleReadRepository;
import com.interviewvault.repo.BookmarkRepository;
import com.interviewvault.repo.UserQuestionProgressRepository;
import com.interviewvault.srs.Mastery;
import com.interviewvault.web.dto.ContentDtos.ArticleState;
import com.interviewvault.web.dto.ContentDtos.QuestionState;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Nạp theo lô trạng thái cá nhân (đã học/ôn, bookmark) cho danh sách nội dung. userId null = ẩn danh. */
@Service
@Transactional(readOnly = true)
public class UserStateService {

    private final UserQuestionProgressRepository progress;
    private final BookmarkRepository bookmarks;
    private final ArticleReadRepository reads;

    public UserStateService(UserQuestionProgressRepository progress, BookmarkRepository bookmarks,
                            ArticleReadRepository reads) {
        this.progress = progress;
        this.bookmarks = bookmarks;
        this.reads = reads;
    }

    public Map<String, QuestionState> questionStates(UUID userId, Collection<String> questionIds) {
        if (userId == null || questionIds.isEmpty()) {
            return Map.of();
        }
        Map<String, UserQuestionProgress> byQuestion = progress.findByUserIdAndQuestionIdIn(userId, questionIds)
            .stream().collect(Collectors.toMap(UserQuestionProgress::getQuestionId, p -> p));
        Set<String> marked = bookmarks.findByUserIdAndItemTypeAndItemIdIn(userId, Bookmark.QUESTION, questionIds)
            .stream().map(Bookmark::getItemId).collect(Collectors.toSet());

        Map<String, QuestionState> out = new HashMap<>();
        for (String id : questionIds) {
            UserQuestionProgress p = byQuestion.get(id);
            Mastery m = Mastery.of(p == null ? null : p.getIntervalDays());
            out.put(id, new QuestionState(m.name(), p == null ? null : p.getDueAt(), marked.contains(id)));
        }
        return out;
    }

    public Map<String, ArticleState> articleStates(UUID userId, Collection<String> articleIds) {
        if (userId == null || articleIds.isEmpty()) {
            return Map.of();
        }
        Set<String> read = reads.findByUserIdAndArticleIdIn(userId, articleIds)
            .stream().map(ArticleRead::getArticleId).collect(Collectors.toSet());
        Set<String> marked = bookmarks.findByUserIdAndItemTypeAndItemIdIn(userId, Bookmark.ARTICLE, articleIds)
            .stream().map(Bookmark::getItemId).collect(Collectors.toSet());

        Map<String, ArticleState> out = new HashMap<>();
        for (String id : articleIds) {
            out.put(id, new ArticleState(read.contains(id), marked.contains(id)));
        }
        return out;
    }
}

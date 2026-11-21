package com.interviewvault.service;

import com.interviewvault.domain.Article;
import com.interviewvault.domain.Question;
import com.interviewvault.domain.QuizQuestion;
import com.interviewvault.web.dto.ContentDtos.ArticleRef;
import com.interviewvault.web.dto.ContentDtos.ArticleState;
import com.interviewvault.web.dto.ContentDtos.ArticleSummary;
import com.interviewvault.web.dto.ContentDtos.CodeBlock;
import com.interviewvault.web.dto.ContentDtos.QuestionDetail;
import com.interviewvault.web.dto.ContentDtos.QuestionState;
import com.interviewvault.web.dto.ContentDtos.QuestionSummary;
import com.interviewvault.web.dto.ContentDtos.QuizQuestionDto;

/** Chuyển entity → DTO. Không truy cập DB (tránh N+1): mọi dữ liệu liên quan do service nạp trước theo lô. */
final class ContentMapper {

    private ContentMapper() {}

    static ArticleRef articleRef(Article a) {
        return new ArticleRef(a.getId(), a.getSlug(), a.getTitle());
    }

    static ArticleSummary articleSummary(Article a, ArticleState state) {
        return new ArticleSummary(a.getId(), a.getSlug(), a.getTitle(), a.getSummary(), a.getTopic(),
            a.getSubtopic(), a.getLevel(), a.getReadTimeMin(), a.getTags(), a.getUpdatedOn(), state);
    }

    static QuestionSummary questionSummary(Question q, ArticleRef article, QuestionState state) {
        return new QuestionSummary(q.getId(), q.getTitle(), q.getTopic(), q.getSubtopic(), q.getLevel(),
            q.isFrequent(), q.getTags(), q.getEstimatedSeconds(), article, state);
    }

    static QuestionDetail questionDetail(Question q, ArticleRef article, QuestionState state) {
        CodeBlock code = q.getCodeText() == null ? null : new CodeBlock(q.getCodeLanguage(), q.getCodeText());
        return new QuestionDetail(q.getId(), q.getTitle(), q.getTopic(), q.getSubtopic(), q.getLevel(),
            q.isFrequent(), q.getTags(), q.getEstimatedSeconds(), article, state,
            q.getShortAnswer(), q.getDetailMd(), code, q.getFollowups(), q.getPitfalls());
    }

    static QuizQuestionDto quiz(QuizQuestion z, ArticleRef article) {
        CodeBlock code = z.getCodeText() == null ? null : new CodeBlock(z.getCodeLanguage(), z.getCodeText());
        return new QuizQuestionDto(z.getId(), z.getTopic(), z.getSubtopic(), z.getLevel(), z.getKind(), z.getTags(),
            z.getQuestionMd(), code, z.getOptions(), z.getAnswers(), z.getExplanationMd(), article);
    }
}

package com.interviewvault.repo;

import com.interviewvault.domain.Question;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Truy vấn hàng đợi ôn tập. Dùng EntityManager + chuỗi JPQL ghép điều kiện chủ đề (tham số tuỳ chọn)
 * để tránh lỗi kiểu tham số null của `:p is null` với PostgreSQL.
 */
@Repository
public class ReviewQueueRepository {

    public record DueRow(Question question, Instant dueAt) {}

    @PersistenceContext
    private EntityManager em;

    public List<DueRow> findDue(UUID userId, Instant now, String topic, int limit) {
        String jpql = "select q, p.dueAt from Question q, UserQuestionProgress p "
            + "where p.questionId = q.id and p.userId = :userId and p.dueAt <= :now"
            + (topic != null ? " and q.topic = :topic" : "")
            + " order by p.dueAt asc, q.id asc";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class)
            .setParameter("userId", userId)
            .setParameter("now", now)
            .setMaxResults(limit);
        if (topic != null) {
            query.setParameter("topic", topic);
        }
        return query.getResultList().stream()
            .map(r -> new DueRow((Question) r[0], (Instant) r[1]))
            .toList();
    }

    public long countDue(UUID userId, Instant now, String topic) {
        String jpql = "select count(p) from Question q, UserQuestionProgress p "
            + "where p.questionId = q.id and p.userId = :userId and p.dueAt <= :now"
            + (topic != null ? " and q.topic = :topic" : "");
        TypedQuery<Long> query = em.createQuery(jpql, Long.class)
            .setParameter("userId", userId)
            .setParameter("now", now);
        if (topic != null) {
            query.setParameter("topic", topic);
        }
        return query.getSingleResult();
    }

    private static final String NEW_FILTER =
        " where not exists (select 1 from UserQuestionProgress p where p.questionId = q.id and p.userId = :userId)";

    public List<Question> findNew(UUID userId, String topic, int limit) {
        String jpql = "select q from Question q" + NEW_FILTER
            + (topic != null ? " and q.topic = :topic" : "")
            + " order by q.frequent desc, q.levelRank asc, q.id asc";
        TypedQuery<Question> query = em.createQuery(jpql, Question.class)
            .setParameter("userId", userId)
            .setMaxResults(limit);
        if (topic != null) {
            query.setParameter("topic", topic);
        }
        return query.getResultList();
    }

    public long countNew(UUID userId, String topic) {
        String jpql = "select count(q) from Question q" + NEW_FILTER
            + (topic != null ? " and q.topic = :topic" : "");
        TypedQuery<Long> query = em.createQuery(jpql, Long.class).setParameter("userId", userId);
        if (topic != null) {
            query.setParameter("topic", topic);
        }
        return query.getSingleResult();
    }
}

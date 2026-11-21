package com.interviewvault.repo;

import com.interviewvault.domain.ExamQuestion;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExamQuestionRepository extends JpaRepository<ExamQuestion, String> {
    List<ExamQuestion> findByExamIdOrderBySeqAsc(String examId);

    void deleteByExamId(String examId);
}

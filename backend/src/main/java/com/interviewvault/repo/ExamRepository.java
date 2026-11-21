package com.interviewvault.repo;

import com.interviewvault.domain.Exam;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExamRepository extends JpaRepository<Exam, String> {
    List<Exam> findAllByOrderByIdAsc();
}

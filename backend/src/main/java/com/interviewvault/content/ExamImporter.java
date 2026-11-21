package com.interviewvault.content;

import com.interviewvault.domain.Exam;
import com.interviewvault.domain.ExamQuestion;
import com.interviewvault.repo.ExamQuestionRepository;
import com.interviewvault.repo.ExamRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Nhập các bài thi từ `content/exams/*.yml` (idempotent: thay toàn bộ câu hỏi của đề, giữ nguyên lịch sử làm bài). */
@Service
public class ExamImporter {

    private static final Logger log = LoggerFactory.getLogger(ExamImporter.class);

    private final ExamRepository exams;
    private final ExamQuestionRepository questions;
    private final Clock clock;

    public ExamImporter(ExamRepository exams, ExamQuestionRepository questions, Clock clock) {
        this.exams = exams;
        this.questions = questions;
        this.clock = clock;
    }

    /** @return số bài thi đã nhập; 0 nếu chưa có thư mục exams/. */
    @Transactional
    public int importAll(Path contentRoot) {
        Path dir = contentRoot.resolve("exams");
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        List<ParsedExam> parsed = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.getFileName().toString().endsWith(".yml")).sorted().toList()) {
                parsed.add(ExamParser.parse(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8)));
            }
        } catch (IOException e) {
            throw new ContentException("exams/", "không đọc được thư mục: " + e.getMessage(), e);
        }
        for (ParsedExam e : parsed) {
            questions.deleteByExamId(e.id());
            questions.flush();
            exams.save(new Exam(e.id(), e.title(), e.description(), e.questions().size(), clock.instant()));
            int seq = 1;
            for (ParsedExam.Q q : e.questions()) {
                questions.save(new ExamQuestion(q.id(), e.id(), seq++, q.topic(), q.level(), q.kind(), q.mustKnow(),
                    q.sourceQuiz(), q.question(), q.options(), q.answers(), q.explanation()));
            }
        }
        log.info("Exam import: {} bài thi", parsed.size());
        return parsed.size();
    }
}

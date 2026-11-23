package com.interviewvault.web;

import com.interviewvault.service.ExamService;
import com.interviewvault.web.dto.ExamDtos.AnswersRequest;
import com.interviewvault.web.dto.ExamDtos.AttemptHistoryItem;
import com.interviewvault.web.dto.ExamDtos.ExamAttemptView;
import com.interviewvault.web.dto.ExamDtos.ExamResult;
import com.interviewvault.web.dto.ExamDtos.ExamSummary;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Bài thi trắc nghiệm tổng hợp. Toàn bộ cần đăng nhập (mặc định của SecurityConfig). */
@RestController
@RequestMapping("/api")
public class ExamController {

    private final ExamService exams;

    public ExamController(ExamService exams) {
        this.exams = exams;
    }

    @PreAuthorize("@perm.has('exams.view')")
    @GetMapping("/exams")
    public List<ExamSummary> list(@AuthenticationPrincipal Jwt jwt) {
        return exams.list(CurrentUser.id(jwt));
    }

    @PreAuthorize("@perm.has('exams.take')")
    @PostMapping("/exams/{examId}/attempts")
    public ResponseEntity<ExamAttemptView> start(@PathVariable String examId, @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).body(exams.start(CurrentUser.id(jwt), examId));
    }

    @PreAuthorize("@perm.has('exams.view')")
    @GetMapping("/exam-attempts")
    public List<AttemptHistoryItem> history(@RequestParam(defaultValue = "20") int limit, @AuthenticationPrincipal Jwt jwt) {
        return exams.history(CurrentUser.id(jwt), limit);
    }

    @PreAuthorize("@perm.has('exams.view')")
    @GetMapping("/exam-attempts/{id}")
    public ExamAttemptView attempt(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return exams.attempt(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('exams.take')")
    @PutMapping("/exam-attempts/{id}/answers")
    public ResponseEntity<Void> save(@PathVariable UUID id, @Valid @RequestBody AnswersRequest req, @AuthenticationPrincipal Jwt jwt) {
        exams.saveAnswers(CurrentUser.id(jwt), id, req.answers());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('exams.take')")
    @PostMapping("/exam-attempts/{id}/submit")
    public ExamResult submit(@PathVariable UUID id, @Valid @RequestBody AnswersRequest req, @AuthenticationPrincipal Jwt jwt) {
        return exams.submit(CurrentUser.id(jwt), id, req.answers());
    }

    @PreAuthorize("@perm.has('exams.view')")
    @GetMapping("/exam-attempts/{id}/result")
    public ExamResult result(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return exams.result(CurrentUser.id(jwt), id);
    }
}

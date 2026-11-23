package com.interviewvault.web;

import com.interviewvault.tutor.TutorService;
import com.interviewvault.web.dto.TutorDtos.AnswerRequest;
import com.interviewvault.web.dto.TutorDtos.QuotaView;
import com.interviewvault.web.dto.TutorDtos.ReportRequest;
import com.interviewvault.web.dto.TutorDtos.SessionSummary;
import com.interviewvault.web.dto.TutorDtos.SessionView;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Ôn tập với AI. Toàn bộ cần đăng nhập (mặc định của SecurityConfig, không nằm trong permitAll). */
@RestController
@RequestMapping("/api/tutor")
public class TutorController {

    private final TutorService tutor;

    public TutorController(TutorService tutor) {
        this.tutor = tutor;
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions")
    public ResponseEntity<SessionView> start(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).body(tutor.start(CurrentUser.id(jwt)));
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @GetMapping("/sessions")
    public List<SessionSummary> list(@RequestParam(defaultValue = "10") int limit, @AuthenticationPrincipal Jwt jwt) {
        return tutor.list(CurrentUser.id(jwt), limit);
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @GetMapping("/sessions/{id}")
    public SessionView get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return tutor.view(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions/{id}/answer")
    public SessionView answer(@PathVariable UUID id, @Valid @RequestBody AnswerRequest req, @AuthenticationPrincipal Jwt jwt) {
        return tutor.answer(CurrentUser.id(jwt), id, req.text(), req.inputMode());
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions/{id}/dont-know")
    public SessionView dontKnow(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return tutor.dontKnow(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions/{id}/skip")
    public SessionView skip(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return tutor.skip(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions/{id}/next")
    public SessionView next(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return tutor.next(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @PostMapping("/sessions/{id}/end")
    public SessionView end(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return tutor.end(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('tutor.report')")
    @PostMapping("/questions/{id}/report")
    public ResponseEntity<Void> report(@PathVariable UUID id, @Valid @RequestBody ReportRequest req, @AuthenticationPrincipal Jwt jwt) {
        tutor.report(CurrentUser.id(jwt), id, req.reason());
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("@perm.has('tutor.chat')")
    @GetMapping("/quota")
    public QuotaView quota(@AuthenticationPrincipal Jwt jwt) {
        return tutor.quota(CurrentUser.id(jwt));
    }
}

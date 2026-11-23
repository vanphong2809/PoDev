package com.interviewvault.web;

import com.interviewvault.service.MockService;
import com.interviewvault.web.dto.MockDtos.AnswerRequest;
import com.interviewvault.web.dto.MockDtos.CreateMockRequest;
import com.interviewvault.web.dto.MockDtos.MockResult;
import com.interviewvault.web.dto.MockDtos.MockSessionSummary;
import com.interviewvault.web.dto.MockDtos.MockSessionView;
import com.interviewvault.web.dto.ReviewDtos.GradeResult;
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

@RestController
@RequestMapping("/api/mock")
public class MockController {

    private final MockService mock;

    public MockController(MockService mock) {
        this.mock = mock;
    }

    @PreAuthorize("@perm.has('mock.run')")
    @PostMapping
    public ResponseEntity<MockSessionView> create(@Valid @RequestBody CreateMockRequest req,
                                                  @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.status(HttpStatus.CREATED).body(mock.create(CurrentUser.id(jwt), req));
    }

    @PreAuthorize("@perm.has('mock.run')")
    @GetMapping
    public List<MockSessionSummary> history(@RequestParam(defaultValue = "20") int limit,
                                            @AuthenticationPrincipal Jwt jwt) {
        return mock.history(CurrentUser.id(jwt), limit);
    }

    @PreAuthorize("@perm.has('mock.run')")
    @GetMapping("/{id}")
    public MockSessionView get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return mock.get(CurrentUser.id(jwt), id);
    }

    @PreAuthorize("@perm.has('mock.run')")
    @PostMapping("/{id}/answers")
    public GradeResult answer(@PathVariable UUID id, @Valid @RequestBody AnswerRequest req,
                              @AuthenticationPrincipal Jwt jwt) {
        return mock.answer(CurrentUser.id(jwt), id, req);
    }

    @PreAuthorize("@perm.has('mock.run')")
    @PostMapping("/{id}/finish")
    public MockResult finish(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return mock.finish(CurrentUser.id(jwt), id);
    }
}

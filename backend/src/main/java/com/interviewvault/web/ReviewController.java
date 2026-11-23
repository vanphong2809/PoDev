package com.interviewvault.web;

import com.interviewvault.service.ReviewService;
import com.interviewvault.web.dto.ReviewDtos.GradePreview;
import com.interviewvault.web.dto.ReviewDtos.GradeRequest;
import com.interviewvault.web.dto.ReviewDtos.GradeResult;
import com.interviewvault.web.dto.ReviewDtos.ReviewQueue;
import com.interviewvault.web.dto.ReviewDtos.ReviewSessionView;
import com.interviewvault.web.dto.ReviewDtos.StartSessionRequest;
import jakarta.validation.Valid;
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
@RequestMapping("/api/review")
public class ReviewController {

    private final ReviewService reviews;

    public ReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    @PreAuthorize("@perm.has('review.run')")
    @GetMapping("/queue")
    public ReviewQueue queue(
            @RequestParam(required = false) String topic,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "10") int newLimit,
            @AuthenticationPrincipal Jwt jwt) {
        return reviews.queue(CurrentUser.id(jwt), topic, limit, newLimit);
    }

    /** Bắt đầu hoặc tiếp tục phiên ôn tập (flashcard). */
    @PreAuthorize("@perm.has('review.run')")
    @PostMapping("/sessions")
    public ReviewSessionView startSession(@RequestBody(required = false) StartSessionRequest req,
                                          @AuthenticationPrincipal Jwt jwt) {
        return reviews.startSession(CurrentUser.id(jwt), req == null ? null : req.topic());
    }

    @PreAuthorize("@perm.has('review.run')")
    @GetMapping("/{questionId}/preview")
    public GradePreview preview(@PathVariable String questionId, @AuthenticationPrincipal Jwt jwt) {
        return reviews.preview(CurrentUser.id(jwt), questionId);
    }

    @PreAuthorize("@perm.has('review.run')")
    @PostMapping("/{questionId}")
    public GradeResult grade(@PathVariable String questionId, @Valid @RequestBody GradeRequest req,
                             @AuthenticationPrincipal Jwt jwt) {
        return reviews.grade(CurrentUser.id(jwt), questionId, req.grade(), req.durationSeconds(),
            ReviewService.SOURCE_REVIEW, req.sessionId());
    }
}

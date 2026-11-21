package com.interviewvault.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** DTO khu Quản trị (Super Admin, Admin). */
public final class AdminDtos {

    private AdminDtos() {}

    public record UserRow(UUID id, String email, String displayName, String role, boolean locked, String lockedReason,
                          Instant lockedAt, Instant createdAt, Instant lastLoginAt, int aiUsedToday,
                          boolean canManage, boolean canChangeRole) {}

    public record LockRequest(@NotBlank(message = "Hãy nhập lý do khoá") @Size(max = 500) String reason) {}

    public record RoleRequest(@NotBlank @Pattern(regexp = "SUPER_ADMIN|ADMIN|DEVELOPER", message = "Vai trò không hợp lệ") String role) {}

    public record Stats(Map<String, Long> usersByRole, long lockedUsers, long newUsers7d, long activeToday, long active7d,
                        long aiCallsToday, long aiCalls7d, long aiTokensToday, long tutorSessionsToday,
                        long examsSubmitted7d, long openReports) {}

    public record ContentStatus(long articles, long questions, long quizQuestions, long exams, long examQuestions,
                                Instant lastImportAt, String lastImportTrigger, Boolean lastImportOk,
                                String lastImportSummary, String lastImportError) {}

    public record ReportRow(UUID id, String status, String reason, Instant createdAt, String reporterEmail,
                            UUID questionId, String topic, String level, String question, List<String> keyPoints,
                            String modelAnswer, String resolutionNote, Instant resolvedAt) {}

    public record ResolveRequest(@Pattern(regexp = "RESOLVED|DISMISSED", message = "Trạng thái không hợp lệ") String status,
                                 @Size(max = 1000) String note) {}

    public record AiSettingsView(boolean enabled, int dailyLimit, List<String> providers, String primaryModel,
                                 boolean editable) {}

    public record AiSettingsRequest(boolean enabled, @Min(0) @Max(10000) int dailyLimit) {}

    public record AuditRow(UUID id, String actorEmail, String actorRole, String action, String targetEmail,
                           String detail, Instant createdAt) {}

    public record Permissions(String role, boolean canManageUsers, boolean canChangeRoles, boolean canEditAiSettings,
                              boolean seesAllAudit) {}
}

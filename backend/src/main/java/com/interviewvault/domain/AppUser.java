package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "app_user")
public class AppUser {

    @Id
    private UUID id;

    @Column(nullable = false)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Column(nullable = false)
    private String role;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "daily_goal_minutes", nullable = false)
    private int dailyGoalMinutes = 30;

    @Column(name = "interview_date")
    private LocalDate interviewDate;

    @Column(nullable = false)
    private boolean locked;

    @Column(name = "locked_at")
    private Instant lockedAt;

    @Column(name = "locked_reason")
    private String lockedReason;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "ai_quota_reset_at")
    private Instant aiQuotaResetAt;

    protected AppUser() {}

    public AppUser(UUID id, String email, String passwordHash, String displayName, String role, Instant createdAt) {
        this.id = id;
        this.email = email;
        this.passwordHash = passwordHash;
        this.displayName = displayName;
        this.role = role;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getDisplayName() { return displayName; }
    public String getRole() { return role; }
    public Instant getCreatedAt() { return createdAt; }
    public int getDailyGoalMinutes() { return dailyGoalMinutes; }
    public LocalDate getInterviewDate() { return interviewDate; }

    public boolean isLocked() { return locked; }
    public Instant getLockedAt() { return lockedAt; }
    public String getLockedReason() { return lockedReason; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public Instant getAiQuotaResetAt() { return aiQuotaResetAt; }

    public void lock(String reason, Instant now) {
        this.locked = true;
        this.lockedAt = now;
        this.lockedReason = reason;
    }

    public void unlock() {
        this.locked = false;
        this.lockedAt = null;
        this.lockedReason = null;
    }

    /** Mã vai trò trong bảng app_role (kiểm tra tồn tại ở tầng service). */
    public void changeRole(String roleCode) { this.role = roleCode; }

    public void touchLogin(Instant now) { this.lastLoginAt = now; }

    public void resetAiQuota(Instant now) { this.aiQuotaResetAt = now; }

    public void updateGoals(int dailyGoalMinutes, LocalDate interviewDate) {
        this.dailyGoalMinutes = dailyGoalMinutes;
        this.interviewDate = interviewDate;
    }
}

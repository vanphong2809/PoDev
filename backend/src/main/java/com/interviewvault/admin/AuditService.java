package com.interviewvault.admin;

import com.interviewvault.domain.AppUser;
import java.time.Clock;
import org.springframework.stereotype.Service;

/** Ghi nhật ký thao tác quản trị (gọi trong cùng giao dịch với thao tác). */
@Service
public class AuditService {

    public static final String LOCK_USER = "LOCK_USER";
    public static final String UNLOCK_USER = "UNLOCK_USER";
    public static final String RESET_AI_QUOTA = "RESET_AI_QUOTA";
    public static final String CHANGE_ROLE = "CHANGE_ROLE";
    public static final String RELOAD_CONTENT = "RELOAD_CONTENT";
    public static final String RESOLVE_REPORT = "RESOLVE_REPORT";
    public static final String UPDATE_AI_SETTINGS = "UPDATE_AI_SETTINGS";

    private final AuditLogRepository repo;
    private final Clock clock;

    public AuditService(AuditLogRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    public void log(AppUser actor, String action, AppUser target, String detail) {
        repo.save(new AuditLog(actor.getId(), actor.getEmail(), actor.getRole(), action,
            target == null ? null : target.getId(), target == null ? null : target.getEmail(), detail, clock.instant()));
    }
}

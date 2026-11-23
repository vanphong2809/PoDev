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
    public static final String UPDATE_ROLE_PERMISSIONS = "UPDATE_ROLE_PERMISSIONS";
    public static final String CREATE_ROLE = "CREATE_ROLE";
    public static final String UPDATE_ROLE = "UPDATE_ROLE";
    public static final String DELETE_ROLE = "DELETE_ROLE";

    private final AuditLogRepository repo;
    private final Clock clock;

    public AuditService(AuditLogRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    public void log(AppUser actor, String action, AppUser target, String detail) {
        repo.save(new AuditLog(actor.getId(), actor.getEmail(), actor.getRole(), action,
            target == null ? null : target.getId(), target == null ? null : target.getEmail(), clip(detail), clock.instant()));
    }

    /** Cột detail tối đa 1000 ký tự (thay đổi ma trận có thể dài). */
    private static String clip(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 997) + "...";
    }
}

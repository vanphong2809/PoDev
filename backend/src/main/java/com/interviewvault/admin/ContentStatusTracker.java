package com.interviewvault.admin;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/** Ghi lại lần nạp nội dung gần nhất (khi khởi động hoặc khi quản trị bấm "Nạp lại"), giữ trong bộ nhớ. */
@Component
public class ContentStatusTracker {

    public record LastImport(Instant at, String trigger, boolean bySuperAdmin, boolean ok, String summary, String error) {
        public LastImport(Instant at, String trigger, boolean ok, String summary, String error) {
            this(at, trigger, false, ok, summary, error);
        }
    }

    private final AtomicReference<LastImport> last = new AtomicReference<>();

    public void record(LastImport r) { last.set(r); }

    public LastImport last() { return last.get(); }
}

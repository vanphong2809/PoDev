package com.interviewvault.content;

import com.interviewvault.config.AppProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Nhập nội dung khi khởi động (tắt bằng CONTENT_IMPORT_ON_STARTUP=false). Lỗi nội dung → dừng app ngay để biết sớm. */
@Component
public class ContentStartupImporter implements ApplicationRunner {

    private final AppProperties props;
    private final ContentImporter importer;
    private final ExamImporter examImporter;

    private final com.interviewvault.admin.ContentStatusTracker tracker;

    public ContentStartupImporter(AppProperties props, ContentImporter importer, ExamImporter examImporter,
                                  com.interviewvault.admin.ContentStatusTracker tracker) {
        this.props = props;
        this.importer = importer;
        this.examImporter = examImporter;
        this.tracker = tracker;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.content().importOnStartup()) {
            ContentImporter.ImportReport r = importer.importAll();
            String summary = r.articlesTotal() + " bài viết, " + r.questionsTotal() + " câu hỏi, " + r.quizzesTotal() + " câu trắc nghiệm";
            // Bài thi tách biệt khỏi nội dung học: lỗi ở đây được ghi log nhưng không chặn khởi động ứng dụng.
            try {
                int exams = examImporter.importAll(java.nio.file.Path.of(props.content().path()));
                tracker.record(new com.interviewvault.admin.ContentStatusTracker.LastImport(java.time.Instant.now(), "Khởi động",
                    true, summary + ", " + exams + " bài thi (" + r.millis() + " ms)", null));
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(ContentStartupImporter.class).error("Nhập bài thi thất bại: {}", e.getMessage(), e);
                tracker.record(new com.interviewvault.admin.ContentStatusTracker.LastImport(java.time.Instant.now(), "Khởi động",
                    false, summary, "Nhập bài thi thất bại: " + e.getMessage()));
            }
        }
    }
}

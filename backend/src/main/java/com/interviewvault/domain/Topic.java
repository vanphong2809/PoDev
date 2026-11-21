package com.interviewvault.domain;

import java.util.Arrays;
import java.util.Optional;

/** 13 chủ đề của InterviewVault. `slug` là giá trị lưu DB / dùng trong URL và file nội dung. */
public enum Topic {
    JAVA("java", "Java"),
    SPRING("spring", "Spring"),
    DESIGN_PATTERN("design-pattern", "Design Pattern"),
    SOLID_CLEAN("solid-clean", "SOLID & Clean Architecture"),
    SYSTEM_DESIGN("system-design", "System Design"),
    SECURITY("security", "Security"),
    KAFKA("kafka", "Kafka"),
    REDIS("redis", "Redis"),
    DATABASE("database", "Database"),
    ELASTICSEARCH("elasticsearch", "Elasticsearch"),
    AWS("aws", "AWS"),
    DEVOPS("devops", "DevOps"),
    AI("ai", "AI & Agents");

    private final String slug;
    private final String displayName;

    Topic(String slug, String displayName) {
        this.slug = slug;
        this.displayName = displayName;
    }

    public String slug() {
        return slug;
    }

    public String displayName() {
        return displayName;
    }

    public static Optional<Topic> fromSlug(String slug) {
        return Arrays.stream(values()).filter(t -> t.slug.equals(slug)).findFirst();
    }
}

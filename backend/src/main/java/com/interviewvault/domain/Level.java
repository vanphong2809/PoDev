package com.interviewvault.domain;

import java.util.Arrays;
import java.util.Optional;

/** 4 cấp độ: Cơ bản → Trung cấp → Nâng cao → Chuyên gia. `rank` dùng để sắp xếp. */
public enum Level {
    BASIC("basic", "Cơ bản", 1),
    INTERMEDIATE("intermediate", "Trung cấp", 2),
    ADVANCED("advanced", "Nâng cao", 3),
    EXPERT("expert", "Chuyên gia", 4);

    private final String slug;
    private final String displayName;
    private final int rank;

    Level(String slug, String displayName, int rank) {
        this.slug = slug;
        this.displayName = displayName;
        this.rank = rank;
    }

    public String slug() {
        return slug;
    }

    public String displayName() {
        return displayName;
    }

    public int rank() {
        return rank;
    }

    public static Optional<Level> fromSlug(String slug) {
        return Arrays.stream(values()).filter(l -> l.slug.equals(slug)).findFirst();
    }
}

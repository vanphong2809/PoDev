package com.interviewvault.repo;

/** Kết quả group-by theo (chủ đề, cấp độ). */
public interface TopicLevelCount {
    String getTopic();

    String getLevel();

    long getTotal();
}

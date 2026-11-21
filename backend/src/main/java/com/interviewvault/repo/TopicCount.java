package com.interviewvault.repo;

/** Kết quả group-by theo chủ đề. */
public interface TopicCount {
    String getTopic();

    long getTotal();
}

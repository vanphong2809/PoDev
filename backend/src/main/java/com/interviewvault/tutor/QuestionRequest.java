package com.interviewvault.tutor;

import java.util.List;

/**
 * Dữ liệu để AI sinh câu hỏi: chủ đề/cấp độ/góc hỏi đã bốc ngẫu nhiên, các mục kiến thức của chủ đề,
 * và các câu cần tránh (tiêu đề câu trong ngân hàng câu hỏi + câu đã hỏi người dùng gần đây).
 */
public record QuestionRequest(QuestionPick pick, String topicName, List<String> outline,
                              List<String> avoidBank, List<String> avoidRecent) {}

package com.interviewvault.articlechat;

import java.util.List;

/** Câu trả lời của model: văn bản Markdown, số token và nguồn web (khi có tra cứu Google Search). */
public record ChatReply(String text, int inputTokens, int outputTokens, List<Source> sources) {

    public record Source(String title, String url) {}
}

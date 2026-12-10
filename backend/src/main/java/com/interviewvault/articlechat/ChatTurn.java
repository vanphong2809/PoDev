package com.interviewvault.articlechat;

/** Một tin nhắn trong hội thoại: {@code role} là {@code user} (người đọc) hoặc {@code model} (AI). */
public record ChatTurn(String role, String text) {

    public static final String USER = "user";
    public static final String MODEL = "model";
}

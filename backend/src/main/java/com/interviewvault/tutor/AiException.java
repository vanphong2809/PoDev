package com.interviewvault.tutor;

/** Lỗi khi gọi model AI. {@code retryable}: lỗi tạm thời (timeout, 429, 5xx) có thể thử lại. */
public class AiException extends RuntimeException {

    public enum Kind { RETRYABLE, BAD_OUTPUT, REFUSED, REJECTED, OUT_OF_QUOTA, NOT_CONFIGURED }

    private final Kind kind;
    private final long retryAfterMillis;

    public AiException(Kind kind, String message) {
        this(kind, message, 0, null);
    }

    public AiException(Kind kind, String message, long retryAfterMillis, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.retryAfterMillis = retryAfterMillis;
    }

    public Kind kind() { return kind; }
    public long retryAfterMillis() { return retryAfterMillis; }
}

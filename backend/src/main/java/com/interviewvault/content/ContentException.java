package com.interviewvault.content;

/** Lỗi định dạng nội dung (front matter, YAML...). Message luôn có tên file để dễ sửa. */
public class ContentException extends RuntimeException {

    public ContentException(String file, String message) {
        super(file + ": " + message);
    }

    public ContentException(String file, String message, Throwable cause) {
        super(file + ": " + message, cause);
    }
}

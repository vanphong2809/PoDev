package com.interviewvault.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Cài đặt hệ thống dạng khoá–giá trị, chỉnh được lúc chạy. */
@Entity
@Table(name = "app_setting")
public class AppSetting {

    @Id
    private String key;
    @Column(nullable = false)
    private String value;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "updated_by")
    private UUID updatedBy;

    protected AppSetting() {}

    public AppSetting(String key, String value, UUID updatedBy, Instant now) {
        this.key = key;
        set(value, updatedBy, now);
    }

    public void set(String value, UUID updatedBy, Instant now) {
        this.value = value;
        this.updatedBy = updatedBy;
        this.updatedAt = now;
    }

    public String getKey() { return key; }
    public String getValue() { return value; }
    public Instant getUpdatedAt() { return updatedAt; }
}

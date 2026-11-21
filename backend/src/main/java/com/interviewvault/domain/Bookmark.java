package com.interviewvault.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "bookmark")
public class Bookmark {

    public static final String ARTICLE = "article";
    public static final String QUESTION = "question";

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "item_type", nullable = false)
    private String itemType;

    @Column(name = "item_id", nullable = false)
    private String itemId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Bookmark() {}

    public Bookmark(UUID userId, String itemType, String itemId, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.itemType = itemType;
        this.itemId = itemId;
        this.createdAt = createdAt;
    }

    public String getItemType() { return itemType; }
    public String getItemId() { return itemId; }
    public Instant getCreatedAt() { return createdAt; }
}

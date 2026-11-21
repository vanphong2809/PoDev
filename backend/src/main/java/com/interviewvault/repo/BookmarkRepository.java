package com.interviewvault.repo;

import com.interviewvault.domain.Bookmark;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookmarkRepository extends JpaRepository<Bookmark, UUID> {

    List<Bookmark> findByUserIdOrderByCreatedAtDesc(UUID userId);

    List<Bookmark> findByUserIdAndItemTypeAndItemIdIn(UUID userId, String itemType, Collection<String> itemIds);

    Optional<Bookmark> findByUserIdAndItemTypeAndItemId(UUID userId, String itemType, String itemId);
}

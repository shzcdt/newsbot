package ru.whattrump.newsbot.store;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface OwnPostRepository extends JpaRepository<OwnPost, Long> {

    List<OwnPost> findByPublishedAtAfterOrderByPublishedAtDesc(LocalDateTime after);

    boolean existsByMessageId(Long messageId);
}

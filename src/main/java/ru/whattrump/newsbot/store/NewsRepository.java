package ru.whattrump.newsbot.store;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface NewsRepository extends JpaRepository<News, Long> {

    java.util.Optional<News> findByUrl(String url);

    List<News> findByStatus(String status);

    List<News> findByStatusInAndPublishedAtAfterOrderByPublishedAtDesc(List<String> statuses, LocalDateTime after);
}

package ru.whattrump.newsbot.store;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface NewsRepository extends JpaRepository<News, Long> {

    java.util.Optional<News> findByUrl(String url);

    long countByStatus(String status);

    @org.springframework.data.jpa.repository.Query(value = """
            SELECT n.* FROM news n WHERE n.status='new' AND (n.published_at>:cutoff OR EXISTS
                (SELECT 1 FROM settings s WHERE s.name='ranker.restore.'||n.id AND s.value='true'))
            ORDER BY n.id
            """,nativeQuery=true)
    List<News> findCandidates(@org.springframework.data.repository.query.Param("cutoff") String cutoff);

    List<News> findByStatus(String status);

    List<News> findByStatusInAndPublishedAtAfterOrderByPublishedAtDesc(List<String> statuses, LocalDateTime after);
}

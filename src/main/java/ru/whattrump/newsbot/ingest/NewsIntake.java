package ru.whattrump.newsbot.ingest;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;

@Service
public class NewsIntake {
    private final JdbcTemplate db;
    private final NewsRepository news;

    public NewsIntake(JdbcTemplate db, NewsRepository news) {
        this.db=db;
        this.news=news;
    }

    @Transactional
    public boolean insert(News item) {
        int claimed = db.update("""
                INSERT INTO seen_hashes(hash,first_seen_at)
                SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM news WHERE url=?)
                ON CONFLICT(hash) DO NOTHING
                """,item.getHash(),item.getCreatedAt().toString(),item.getUrl());
        if (claimed==0) return false;
        news.saveAndFlush(item);
        return true;
    }
}

package ru.whattrump.newsbot.ops;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Миграции уже существующей БД (schema.sql умеет только CREATE IF NOT EXISTS —
 * новые колонки в старые таблицы так не добавить). Выполняется на старте до
 * работы планировщика и веб-панели.
 */
@Component
public class SchemaMigrator {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);

    private final JdbcTemplate jdbc;

    public SchemaMigrator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void migrate() {
        addColumnIfMissing("drafts", "video_path", "TEXT");
    }

    private void addColumnIfMissing(String table, String column, String type) {
        try {
            List<String> cols = jdbc.query(
                    "PRAGMA table_info(" + table + ")",
                    (rs, i) -> rs.getString("name"));
            if (cols.contains(column)) {
                return;
            }
            jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
            log.info("Миграция: {} +колонка {}", table, column);
        } catch (Exception e) {
            log.warn("Миграция {}.{} не удалась: {}", table, column, e.getMessage());
        }
    }
}

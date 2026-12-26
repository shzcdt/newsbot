package ru.whattrump.newsbot.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class RestoreTest {
    @Test
    void restorePreservesSnapshotThenMigratesPendingPublication(@TempDir Path temp) {
        var ds=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("origin.db"));
        var source=new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        new SchemaMigrator(source).migrate();
        source.update("INSERT INTO news(id,title,status) VALUES(42,'snapshot','sent')");
        source.update("""
                INSERT INTO publication_intents(channel,logical_key,draft_id,revision,state)
                VALUES('fixture','news/42',1,'r','sending')
                """);
        var copy=temp.resolve("copy.db");
        source.update("VACUUM INTO ?",copy.toString());
        source.update("UPDATE news SET title='later' WHERE id=42");
        var restored=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+copy));
        assertEquals("ok",restored.queryForObject("PRAGMA integrity_check",String.class));
        new SchemaMigrator(restored).migrate();
        assertEquals("snapshot",restored.queryForObject("SELECT title FROM news WHERE id=42",String.class));
        assertEquals("unknown",restored.queryForObject("SELECT state FROM publication_intents",String.class));
        assertEquals("sending",source.queryForObject("SELECT state FROM publication_intents",String.class));
    }
}

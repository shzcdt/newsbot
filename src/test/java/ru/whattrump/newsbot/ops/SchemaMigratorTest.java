package ru.whattrump.newsbot.ops;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SchemaMigratorTest {
    @TempDir Path temp;
    JdbcTemplate db;
    SchemaMigrator migrator;

    @BeforeEach
    void setup() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("test.db")));
        migrator = new SchemaMigrator(db);
    }

    void start() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(db.getDataSource());
        migrator.migrate();
    }

    @Test
    void freshAndRestart() {
        start();
        start();
        assertEquals(17, db.queryForObject("SELECT count(*) FROM schema_versions", Integer.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM settings", Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM pragma_table_info('media_assets') WHERE name='preview_allowed'",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM pragma_table_info('media_assets') WHERE name='preview_until'",Integer.class));
    }

    @Test
    void preservesLegacyRows() {
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY, text TEXT)");
        db.update("INSERT INTO drafts VALUES (42,'original')");
        start();
        db.update("UPDATE drafts SET video_path='clip'");
        start();
        assertEquals("original", db.queryForObject(
                "SELECT text FROM drafts WHERE id=42 AND video_path='clip'", String.class));
    }

    @Test
    void rejectsTamperingAndFutureSchema() {
        start();
        db.update("INSERT INTO schema_versions(version,checksum) VALUES(99,'future')");
        assertThrows(IllegalStateException.class, migrator::migrate);
        db.update("DELETE FROM schema_versions WHERE version=99");
        db.update("UPDATE schema_versions SET checksum='wrong'");
        assertThrows(IllegalStateException.class, migrator::migrate);
    }

    @Test
    void rollsBackDdlWhenRegistryWriteFails() {
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        db.execute("CREATE TABLE schema_versions(version INTEGER PRIMARY KEY, checksum TEXT)");
        db.execute("CREATE TRIGGER fail BEFORE INSERT ON schema_versions BEGIN SELECT RAISE(ABORT,'test'); END");
        assertThrows(DataAccessException.class, migrator::migrate);
        assertEquals(0, db.queryForObject(
                "SELECT count(*) FROM pragma_table_info('drafts') WHERE name='video_path'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM schema_versions", Integer.class));
    }
}

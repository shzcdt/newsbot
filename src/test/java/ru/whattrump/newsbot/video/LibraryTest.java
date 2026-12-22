package ru.whattrump.newsbot.video;

import java.time.*;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import static org.junit.jupiter.api.Assertions.*;

class LibraryTest {
    @Test
    void approvedAssetsOnly(@TempDir Path temp) {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        var library = new MediaLibrary(db,Clock.fixed(Instant.EPOCH,ZoneOffset.UTC));
        var clip = new VideoProvider.Clip("asset","Сценка",15,null,"hash",null,Instant.EPOCH.plusSeconds(60));
        assertThrows(IllegalArgumentException.class,()->library.approve("local",clip,"теги",""));
        library.approve("local",clip,"Паника рынок","fixture");
        assertNull(library.search("рынок").getFirst().lastUse());
        assertTrue(library.used(1,"a"));
        assertFalse(library.used(1,"a"));
        assertEquals(Instant.EPOCH,library.search("рынок").getFirst().lastUse());
        library.revoke(1);
        assertTrue(library.search("рынок").isEmpty());
    }
}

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
    @Test
    void matchesWordsAndBuildsBoundedFallback(@TempDir Path temp) {
        var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        var library=new MediaLibrary(db,Clock.fixed(Instant.EPOCH,ZoneOffset.UTC));
        for (int i=0;i<8;i++) {
            var clip=new VideoProvider.Clip("asset"+i,i==7?"Принтер ожил":"Фоновая сцена",15,
                    null,"hash"+i,null,Instant.EPOCH.plusSeconds(60));
            library.approve("local",clip,i==7?"бумага офис":"кошка","fixture");
        }
        assertEquals("8",library.search("мем принтер офис").getFirst().id());
        assertTrue(library.search("биржевой брокер").isEmpty());
        assertEquals(6,library.fallback(java.util.List.of("биржевой брокер")).size());
        assertEquals("8",library.fallback(java.util.List.of("бумага принтер")).getFirst().id());
        library.revoke(8);
        assertTrue(library.search("принтер офис").isEmpty());
    }
    @Test
    void editorCooldownUsesHashAcrossIdsAndExpires(@TempDir Path temp) {
        var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY,created_at TEXT)");
        new SchemaMigrator(db).migrate();
        var now=Instant.parse("2026-12-24T00:00:00Z");
        var library=new MediaLibrary(db,Clock.fixed(now,ZoneOffset.UTC));
        for (String id:java.util.List.of("cat","mirror","other")) {
            library.approve("local",new VideoProvider.Clip(id,"Сцена",10,null,
                    id.equals("other")?"other":"cat",null,now.plus(Duration.ofDays(30))),"реакция офис","fixture");
        }
        db.update("INSERT INTO editor_video_history VALUES('cat',?)",now.minusSeconds(300).toEpochMilli());
        assertEquals(1,library.search("офис").size());
        assertEquals("other",library.fallback(java.util.List.of("бюрократия")).getFirst().hash());
        db.update("UPDATE editor_video_history SET shown_at=?",now.minus(Duration.ofDays(7)).toEpochMilli());
        assertEquals(3,library.search("офис").size());
    }
}

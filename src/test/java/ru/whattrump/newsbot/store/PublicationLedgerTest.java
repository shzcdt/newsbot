package ru.whattrump.newsbot.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ops.SchemaMigrator;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;


class PublicationLedgerTest {
    @TempDir Path temp;
    JdbcTemplate db;
    PublicationLedger ledger;
    TransactionTemplate tx;
    Draft d;

    @BeforeEach
    void init() {
        var source = new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db"));
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        db = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        new SchemaMigrator(db).migrate();
        var props = new AppProperties("Europe/Moscow", "test", 7L, "admin",
                null, null, null, null, null, null, null, null, null, null, null, 0, null, 0);
        ledger = new PublicationLedger(db, props);
        db.update("INSERT INTO news(id,status) VALUES(3,'sent')");
        d = card(1, 3L);
    }

    Draft card(long id, Long news) {
        Draft draft = new Draft();
        draft.setId(id);
        draft.setText("text");
        draft.setNewsId(news);
        draft.setTgMessageId(id);
        draft.setCreatedAt(LocalDateTime.of(2026, 12, 15, 11, 0));
        db.update("INSERT INTO drafts(id,news_id,text,status,tg_message_id) VALUES(?,?,'text','sent',?)", id, news, id);
        ledger.bind(draft, "start"+id);
        return draft;
    }

    @Test void legacyReissueIsSingleUseAndNeverRebindsCurrentCard() {
        assertFalse(ledger.claimLegacy(d));
        db.update("DELETE FROM moderation_cards");
        db.update("UPDATE drafts SET channel_message_id=88");
        assertFalse(ledger.claimLegacy(d));
        db.update("UPDATE drafts SET channel_message_id=NULL");
        assertTrue(ledger.claimLegacy(d));
        assertFalse(ledger.claimLegacy(d));
        assertNull(ledger.lookup("start1",7,7,1));
        d.setTgMessageId(31L);
        ledger.bind(d,"fresh");
        assertEquals(1L,ledger.lookup("fresh",7,7,31));
        assertNull(ledger.lookup("fresh",7,7,1));
        assertFalse(ledger.claimLegacy(d));
    }

    boolean act(Draft draft, String token, String action, String next) {
        return tx.execute(status -> ledger.advance(draft, token, action, next));
    }

    @Test
    void doubleTapAndRestart() throws Exception {
        assertTrue(act(d,"start1","pub","yes"));
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { gate.await(); return act(d,"yes","pubok","a"); });
            var b = pool.submit(() -> { gate.await(); return act(d,"yes","pubok","b"); });
            gate.countDown();
            assertNotEquals(a.get(), b.get());
        }
        new SchemaMigrator(db).migrate();
        assertEquals("unknown", db.queryForObject("SELECT state FROM publication_intents",String.class));
        Draft other = card(2, 3L);
        assertTrue(act(other,"start2","pub","second"));
        assertFalse(act(other,"second","pubok","c"));
    }

    @Test
    void bindsSenderChatAndMessage() {
        assertNull(ledger.lookup("start1",8,7,1));
        assertNull(ledger.lookup("start1",7,8,1));
        assertNull(ledger.lookup("start1",7,7,2));
        assertEquals(1L,ledger.lookup("start1",7,7,1));
        assertFalse(act(d,"start1","pubok","forged"));
        assertTrue(act(d,"start1","pub","yes"));
        assertTrue(act(d,"yes","cancel","again"));
        assertFalse(act(d,"yes","pubok","late"));
        assertTrue(act(d,"again","rej","end"));
        assertEquals("rejected",db.queryForObject("SELECT status FROM news",String.class));
    }

    @Test
    void changedContent() {
        assertTrue(act(d,"start1","pub","yes"));
        db.update("UPDATE drafts SET text='changed'");
        assertFalse(act(d,"yes","pubok","late"));
        d.setText("changed");
        assertFalse(act(d,"yes","pubok","late"));
        db.update("UPDATE drafts SET video_path='other',text='text'");
        d.setText("text");
        assertFalse(act(d,"yes","pubok","late"));
    }

    @Test
    void digestSlotAndRollback() {
        var digest = card(2,null);
        assertTrue(act(digest,"start2","pub","yes"));
        assertTrue(act(digest,"yes","pubok","sent"));
        tx.executeWithoutResult(status -> { ledger.finish(digest,10L); status.setRollbackOnly(); });
        assertEquals("sending",db.queryForObject("SELECT state FROM publication_intents",String.class));
        ledger.finish(digest,10L);
        var duplicate = card(3,null);
        assertTrue(act(duplicate,"start3","pub","another"));
        assertFalse(act(duplicate,"another","pubok","never"));
        assertEquals(10L,db.queryForObject("SELECT message_id FROM publication_intents",Long.class));
    }

    @Test void snapshotRejectsTamperedBytes() throws Exception {
        var path = temp.resolve("clip");
        java.nio.file.Files.write(path,new byte[]{1,2});
        var original=MediaSnapshot.captureVideo(path);
        ledger.bind(d,"clip",original);
        java.nio.file.Files.write(path,new byte[]{3});
        original.payload()[0]=8;
        assertArrayEquals(new byte[]{1,2},ledger.media(d).payload());
        db.update("UPDATE moderation_media SET payload=? WHERE draft_id=1",new byte[]{9});
        assertThrows(IllegalStateException.class, () -> ledger.media(d));
    }
}

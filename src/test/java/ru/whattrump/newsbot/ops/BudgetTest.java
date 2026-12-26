package ru.whattrump.newsbot.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.time.*;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class BudgetTest {
    @Test
    void concurrencyAndBoundaries(@TempDir Path temp) throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        Clock clock = Clock.fixed(Instant.EPOCH,ZoneOffset.UTC);
        var ledger = new BudgetLedger(db,clock,"fixture",10,15);
        assertFalse(new BudgetLedger(db,clock,"zero",0,0).reserve("a",1));
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->ledger.reserve("a",10));
            var b=pool.submit(()->ledger.reserve("b",10));
            assertNotEquals(a.get(),b.get());
            String key=a.get()?"a":"b";
            ledger.settle(key,8);
            ledger.settle(key,8);
            assertFalse(ledger.reserve(key,1));
            assertThrows(IllegalStateException.class,()->ledger.settle(key,3));
        }
        var tomorrow = new BudgetLedger(db,Clock.offset(clock,Duration.ofDays(1)),"fixture",10,15);
        assertFalse(tomorrow.reserve("c",8));
        assertTrue(tomorrow.reserve("c",7));
        assertTrue(new BudgetLedger(db,Clock.offset(clock,Duration.ofDays(31)),"fixture",10,15).reserve("d",10));
    }

    @Test void overageStopsFuturePeriods(@TempDir Path temp) {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        Clock clock = Clock.fixed(Instant.EPOCH,ZoneOffset.UTC);
        var ledger = new BudgetLedger(db,clock,"fixture",10,15);
        assertTrue(ledger.reserve("first",10));
        ledger.settle("first",12);
        var later = new BudgetLedger(db,Clock.offset(clock,Duration.ofDays(31)),"fixture",10,15);
        assertFalse(later.reserve("second",10));
        assertEquals(12L,db.queryForObject("SELECT actual FROM api_usage",Long.class));
        assertFalse(later.reconcile("first",10,"invoice"));
        assertTrue(later.reconcile("first",12,"invoice"));
        assertTrue(later.reserve("second",10));
        assertFalse(later.reserve("unknown",1));
        assertEquals(2,BudgetLedger.maximumCost(1000,1000,100,200,2));
    }

    @Test void tiktokPortUsesFixtureAndHoldsTheReserve(@TempDir Path temp) {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        var ledger = new BudgetLedger(db,Clock.systemUTC(),"fixture-tiktok",10,10);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var port = new ru.whattrump.newsbot.video.TikTokSearchPort("news/1",(q,limit,maximum)-> {
            calls.incrementAndGet();
            assertEquals(10,maximum);
            return new ru.whattrump.newsbot.video.TikTokSearchPort.Result(java.util.List.of(),null);
        },ledger,10,5);
        assertThrows(IllegalStateException.class,()->port.search("reaction meme"));
        assertTrue(port.search("another reaction").isEmpty());
        assertEquals(1,calls.get());
    }
}

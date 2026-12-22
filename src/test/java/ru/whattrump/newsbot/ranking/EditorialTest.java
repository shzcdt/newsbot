package ru.whattrump.newsbot.ranking;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import ru.whattrump.newsbot.editorial.EditorialStore;
import ru.whattrump.newsbot.llm.StructuredOutput;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static ru.whattrump.newsbot.editorial.EditorialStore.Decision.*;

class EditorialTest {
    @TempDir Path temp;
    JdbcTemplate db;
    EditorialStore store;
    static final String RESPONSE = """
            {"newsId":5,"scores":{"style":80,"formatability":50,"meme":75,"unusual":70,"topic":85,"importance":60},
            "reasons":{"style":"a","formatability":"b","meme":"c","unusual":"d","topic":"e","importance":"f"},
            "recommendation":"pass","evidence":["source:1"]}
            """;

    @BeforeEach
    void init() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        store = new EditorialStore(db);
    }

    @Test
    void paired() {
        var ranker = new ShadowRanker(db);
        for (int i=0;i<2;i++) ranker.compare(5,"hash","fixture","p","prompt",RESPONSE,Set.of(),Set.of(),75,65);
        assertEquals(java.util.List.of(7675,7075),db.queryForList(
                "SELECT score FROM shadow_assessments ORDER BY policy",Integer.class));
        assertEquals(2, db.queryForObject("SELECT count(*) FROM shadow_assessments WHERE route='pass'",Integer.class));
        ranker.compare(6,"hash","fixture","p","prompt","",Set.of("other"),Set.of(),75,65);
        assertEquals(2,db.queryForObject("SELECT count(*) FROM shadow_assessments",Integer.class));
    }

    @Test
    void replaysOnlyTheMatchingSnapshot() throws Exception {
        var item = new ru.whattrump.newsbot.store.News();
        item.setId(5L);
        item.setText("Текст");
        var candidates = java.util.List.of(new ru.whattrump.newsbot.ingest.DedupService.Candidate(item, java.util.List.of()));
        var shadow = new ShadowReplay(new ShadowRanker(db), temp.toString(), 75, 71);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var file = temp.resolve("5.json");
        var saved = new ShadowReplay.Saved("bad","profile","prompt","fixture",RESPONSE);
        java.nio.file.Files.writeString(file, mapper.writeValueAsString(saved));
        shadow.observe(candidates);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM shadow_assessments",Integer.class));
        saved = new ShadowReplay.Saved(ShadowReplay.snapshot(item),"profile","prompt","fixture",RESPONSE);
        java.nio.file.Files.writeString(file, mapper.writeValueAsString(saved));
        new ShadowReplay(new ShadowRanker(db), "", 75, 71).observe(candidates);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM shadow_assessments",Integer.class));
        shadow.observe(candidates);
        assertEquals(2,db.queryForObject("SELECT count(*) FROM shadow_assessments",Integer.class));
    }

    @Test
    void strict() {
        for (String invalid : new String[]{"", "{}", "null",RESPONSE+"{}", RESPONSE.replace("80","101"),
                RESPONSE.replace("80","80.1"), RESPONSE.replace("80","\"80\""),
                RESPONSE.replace("80","80,\"style\":90"),RESPONSE.replace("source:1","other")}) {
            assertThrows(IllegalArgumentException.class, () -> StructuredOutput.assessment(5,invalid));
        }
    }

    @Test
    void independentSignals() {
        Instant t=Instant.EPOCH;
        assertTrue(store.record("1","a","Рынок акций",NEWS_APPROVE,null,null,t));
        assertFalse(store.record("1","a","Рынок акций",NEWS_APPROVE,null,null,t));
        store.record("2","a","Рынок акций",MEME_REJECT,"v","мем",t);
        store.record("3","a","Рынок акций",NEWS_REJECT,null,null,t.plusSeconds(5));
        assertTrue(store.examples("a","рынок",t.plusSeconds(1),false).isEmpty());
        assertTrue(store.examples("x","рынок",t,false).isEmpty());
        assertEquals(NEWS_APPROVE,store.examples("x","рынок",t.plusSeconds(1),false).getFirst().decision());
        assertEquals(MEME_REJECT,store.examples("x","рынок",t.plusSeconds(1),true).getFirst().decision());
        assertEquals(NEWS_REJECT,store.examples("x","рынок",t.plusSeconds(6),false).getFirst().decision());
    }

    @Test
    void manualActivation() {
        store.addProfile("A","profile",Instant.EPOCH);
        store.addProfile("B","future",Instant.now().plusSeconds(300));
        assertTrue(store.activate("A",null));
        assertFalse(store.activate("B","A"));
        assertFalse(store.activate("A",null));
    }
}

package ru.whattrump.newsbot.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.BudgetLedger;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DeepSeekBudgetIntegrationTest {
    @Test void estimateKeepsFullReserveAndUnknownActual(@TempDir Path temp) {
        var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("estimate.db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        var ledger=new BudgetLedger(db,Clock.systemUTC(),"deepseek-video",10000,10000);
        assertTrue(ledger.reserveDeepSeek("old",7560,10000,10000));
        assertFalse(ledger.reserveDeepSeek("blocked",1,10000,10000));
        db.update("INSERT INTO usage_estimates(provider,operation,reserved,approval) VALUES('deepseek-video','old',7560,'ESTIMATE:fixture')");
        assertFalse(ledger.reserveDeepSeek("over",2441,10000,10000));
        assertTrue(ledger.reserveDeepSeek("remaining",2440,10000,10000));
        assertNull(db.queryForObject("SELECT actual FROM api_usage WHERE operation='old'",Long.class));
        assertFalse(ledger.reserveDeepSeek("another",1,10000,10000));
    }

    @Test void allModesShareCapAndUnknownStopsOtherModules(@TempDir Path temp) throws Exception {
        var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("budget.db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        new SchemaMigrator(db).migrate();
        var requestCount=new java.util.concurrent.atomic.AtomicInteger();
        var response=new ObjectMapper().readTree("""
                {"usage":{"prompt_tokens":10,"completion_tokens":10,"prompt_cache_hit_tokens":1},
                 "choices":[{"finish_reason":"stop","message":{"content":"ok"}}]}
                """);
        var client=new DeepSeekClient("fixture","https://example.invalid","deepseek-flash") {
            @Override protected JsonNode exchange(Map<String,Object> payload) {
                if (payload.containsKey("response_format")) {
                    assertTrue(payload.get("messages").toString().contains("json"));
                    assertEquals(Map.of("type","json_object"),payload.get("response_format"));
                }
                if (requestCount.incrementAndGet()==4) throw new IllegalStateException("unknown");
                return response;
            }
        };
        var module=new BudgetLedger(db,Clock.systemUTC(),"deepseek-fixture",100000,100000);
        assertNull(client.chat("before configuration"));
        client.configureBudgets(db,100000,100000,100000,100000);
        assertEquals("ok",client.chat("rewrite"));
        assertEquals("ok",client.structuredRewrite("system","source"));
        assertEquals("ok",client.structured("association","system","data",module,300));
        assertNull(client.chat("digest unknown"));
        assertThrows(IllegalStateException.class,()->client.structured("video","system","data",module,300));
        assertEquals(4,requestCount.get());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM api_usage WHERE actual IS NULL",Integer.class));
        assertFalse(new BudgetLedger(db,Clock.systemUTC(),"unrelated",100000,100000)
                .reserveDeepSeek("attempt",1,100000,100000));
    }
}

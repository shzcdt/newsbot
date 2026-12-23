package ru.whattrump.newsbot.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import ru.whattrump.newsbot.editorial.EditorialStore;
import ru.whattrump.newsbot.llm.DeepSeekClient;
import ru.whattrump.newsbot.ops.BudgetLedger;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.video.*;

import java.nio.file.Path;
import java.time.*;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AssociationPipelineTest {
    @Test
    void fixtureFlowsFromAssociationThroughEditorialDecision(@TempDir Path temp) throws Exception {
        var ds=new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("test.db"));
        var db=new JdbcTemplate(ds);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        new SchemaMigrator(db).migrate();
        db.update("INSERT INTO news(id,title,hash,status) VALUES(5,'Новые правила','fixture','sent')");
        db.update("INSERT INTO drafts(id,news_id,status) VALUES(7,5,'sent')");
        var clock=Clock.systemUTC();
        var library=new MediaLibrary(db,clock);
        library.approve("local",new VideoProvider.Clip("example","очередь за справкой скетч",10,null,"fixture-hash",null,
                clock.instant().plusSeconds(1000)),"очередь за справкой скетч","разрешённая фикстура");
        var json=new ObjectMapper();
        var scene=new AssociationV41.Idea("бюрократия","Посетитель снова приносит справку к закрывшемуся окну",
                "hypothetical","круг согласований",List.of("очередь за справкой скетч"),
                List.of("endless paperwork comedy"),8,80,85,List.of(),"keep");
        var reject=new AssociationV41.Idea("сводка","Диктор читает дословно новый текст",
                "hypothetical","нет сопоставления",List.of("новости новый закон"),List.of("breaking news updates"),
                90,10,20,List.of("news"),"reject");
        String payload=json.writeValueAsString(new AssociationV41("Закон","Задержка","Ирония","Повтор","цикл",
                List.of(scene,reject,reject)));
        var client=new DeepSeekClient("","https://example.invalid","fixture") {
            @Override
            public String structured(String operation,String system,String data,BudgetLedger budget,int output) {
                assertTrue(data.contains("fixture profile"));
                assertTrue(data.contains("Паттерн из импорта"));
                assertTrue(data.contains("Публичный пример стиля без редакторской оценки"));
                assertFalse(data.contains("будущее_не_используй"));
                assertTrue(system.contains("paperwork loop comedy sketch"));
                assertTrue(budget.reserveDeepSeek(operation,10,100,100));
                budget.settle(operation,4);
                return payload;
            }
        };
        var settings=new ru.whattrump.newsbot.ops.RuntimeSettings(null,null) {
            @Override public String get(String name) { return null; }
        };
        var suggestions=new VideoSuggestions(db,settings,null,false);
        var editorial=new EditorialStore(db);
        editorial.addProfile("profile","fixture profile",Instant.EPOCH);
        assertTrue(editorial.activate("profile",null));
        db.update("INSERT INTO editorial_pattern_bundles VALUES (?,?,?,?)","profile","fixture-patterns",
                "[\"Паттерн из импорта\"]",0);
        db.update("INSERT INTO editorial_history VALUES (?,?,?,?,?,?)","fixture",1,0,"past","Новые правила для города","fixture");
        db.update("INSERT INTO editorial_history VALUES (?,?,?,?,?,?)","fixture",2,
                Instant.now().plusSeconds(1000).toEpochMilli(),"future","Новые правила будущее_не_используй","fixture");
        var preview=new AssociationPreview(db,new AssociationGenerator(client,json),editorial,json,suggestions,settings,true,100,100);
        var item=new News();
        item.setId(5L);
        item.setTitle("Новые правила");
        item.setText("Введены новые правила");
        item.setHash("fixture");
        item.setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        preview.observe(item);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM association_previews",Integer.class));
        assertEquals(1,suggestions.find(7).size());
        assertTrue(suggestions.feedback(7,1,false,"Можно точнее"));
        assertFalse(suggestions.feedback(7,1,false,"Повтор"));
        assertEquals("sent",db.queryForObject("SELECT status FROM news WHERE id=5",String.class));
        assertEquals(1,editorial.examples("other","очередь справкой",Instant.now().plusSeconds(1),true).size());
        assertTrue(editorial.examples("other","очередь справкой",Instant.now().plusSeconds(1),false).isEmpty());
        String previous=suggestions.find(7).getFirst().version();
        preview.observe(item);
        assertNotEquals(previous,suggestions.find(7).getFirst().version());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM video_lists WHERE news_id=5",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM api_usage",Integer.class));
        assertTrue(suggestions.feedback(7,1,false,"Новый список"));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM editorial_events WHERE kind='MEME_REJECT'",Integer.class));
        library.revoke(1);
        assertTrue(suggestions.find(7).isEmpty());
        assertFalse(suggestions.feedback(7,1,true,null));
    }
}

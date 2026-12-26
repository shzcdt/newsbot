package ru.whattrump.newsbot.bot;

import com.pengrad.telegrambot.request.BaseRequest;
import com.pengrad.telegrambot.response.BaseResponse;
import com.pengrad.telegrambot.response.SendResponse;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.store.*;

import java.nio.file.Path;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

@org.springframework.test.context.TestExecutionListeners(
        org.springframework.test.context.support.DependencyInjectionTestExecutionListener.class)
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE, properties={
        "bot.token=", "deepseek.api-key=", "app.editor-chat-id=7", "app.channel-username=fixture",
        "app.cycle-cron=-", "app.ingest-cron=-", "app.digest-cron=-", "app.backup-cron=-",
        "app.publish-enabled=false", "app.publish-mode=auto", "app.dedup.embeddings=false"})
class PublisherIntegrationTest {
    @TempDir static Path dir;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + dir.resolve("integration.db"));
    }

    @Autowired PublicationLedger ledger;
    @Autowired AppProperties props;
    @Autowired RuntimeSettings runtime;
    @Autowired DraftRepository drafts;
    @Autowired NewsRepository news;
    @Autowired OwnPostRepository own;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate db;
    Draft d;
    Publisher publisher;
    int calls;
    SendResponse response;

    @BeforeEach
    void init() {
        var stub = new BotService(props,"",drafts,news,null,null,runtime,ledger,null,null) {
            @Override public boolean enabled() { return true; }
            @Override public void notifyEditor(String text) {}
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                if (request instanceof com.pengrad.telegrambot.request.EditMessageReplyMarkup) return null;
                calls++;
                return (R) response;
            }
        };
        publisher = new Publisher(props,stub,drafts,news,own,ledger,tx,runtime,true);
        var item = new News();
        item.setStatus("sent");
        d = new Draft();
        d.setNewsId(news.save(item).getId());
        d.setStatus("sent");
        d.setText("Проверка");
        d.setCreatedAt(LocalDateTime.now());
        d.setTgMessageId(55L);
        d.setImageUrl("https://example.invalid/photo");
        drafts.save(d);
        String first = ledger.token();
        ledger.bind(d,first,new MediaSnapshot("photo",new byte[]{1,2,3}));
        assertTrue(ledger.advance(d,first,"pub","yes"+d.getId()));
    }

    private String state() {
        return db.queryForObject("SELECT state FROM publication_intents WHERE draft_id=?",String.class,d.getId());
    }

    @Autowired ru.whattrump.newsbot.ingest.NewsIntake intake;

    @Test
    void intakeRollsBackHashWhenNewsInsertFails() {
        var item = new News();
        item.setUrl("https://example.invalid/fixture-news");
        item.setHash("fixture-intake");
        item.setCreatedAt(LocalDateTime.now());
        db.execute("""
                CREATE TRIGGER reject_fixture BEFORE INSERT ON news WHEN NEW.hash='fixture-intake'
                BEGIN SELECT RAISE(ABORT,'fixture'); END
                """);
        try {
            assertThrows(RuntimeException.class, () -> intake.insert(item));
            assertEquals(0,db.queryForObject("SELECT count(*) FROM seen_hashes WHERE hash='fixture-intake'",Integer.class));
        } finally {
            db.execute("DROP TRIGGER reject_fixture");
        }
        assertTrue(intake.insert(item));
        assertFalse(intake.insert(item));
    }

    @Autowired ru.whattrump.newsbot.pipeline.CandidateLease leases;

    @Test void leaseRecoversPreparationButNeverUncertainDelivery() {
        var item = new News();
        item.setStatus("new");
        long id = news.save(item).getId();
        var now = java.time.Instant.EPOCH;
        var first = leases.claim(id,now);
        assertNotNull(first);
        assertNull(leases.claim(id,now));
        var after = now.plusSeconds(601);
        var second = leases.claim(id,after);
        assertNotNull(second);
        assertFalse(leases.startDelivery(id,first,after));
        assertTrue(leases.startDelivery(id,second,after));
        leases.finishDelivery(id,second);
        assertNull(leases.claim(id,after.plusSeconds(10000)));
        db.update("UPDATE news SET status='sent' WHERE id=?",id);
        leases.finishDelivery(id,second);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM candidate_leases WHERE news_id=?",Integer.class,id));
    }

    @Test void sourceToPublishedVideoAndFeedback() throws Exception {
        var config = new AppProperties("Europe/Moscow", "fixture", 7L, "admin",
                null,null,null,null,new AppProperties.Window(java.util.Set.of(),java.time.LocalTime.MIN,
                java.time.LocalTime.MAX,1),java.util.List.of(new AppProperties.Source(
                "rss","Fixture","https://example.invalid/rss","ru",1)),
                new AppProperties.Dedup(false,.95,.6,.8,7),java.util.List.of("блокировка_фикстуры"),
                java.util.List.of(),"",null,0,null,0);
        var editorial = new ru.whattrump.newsbot.editorial.EditorialStore(db);
        editorial.addProfile("flow-fixture","Проверенный нейтральный стиль",java.time.Instant.EPOCH);
        assertTrue(editorial.activate("flow-fixture",null));
        var json = new ObjectMapper();
        var idea = new ru.whattrump.newsbot.video.AssociationV41.Idea("бюрократия",
                "Редактор снова встаёт в очередь за справкой","hypothetical","круг согласований",
                java.util.List.of("очередь за справкой скетч"),java.util.List.of("endless paperwork comedy"),
                10,85,90,java.util.List.of(),"keep");
        var reject = new ru.whattrump.newsbot.video.AssociationV41.Idea("сводка",
                "Диктор читает дословно новый текст","hypothetical","нет сопоставления",
                java.util.List.of("новости новый закон"),java.util.List.of("breaking news updates"),
                90,10,20,java.util.List.of("news"),"reject");
        String associations=json.writeValueAsString(new ru.whattrump.newsbot.video.AssociationV41(
                "Правила","Задержка","Ирония","Повтор","цикл",java.util.List.of(idea,reject,reject)));
        var fakeModel=new ru.whattrump.newsbot.llm.DeepSeekClient("","https://example.invalid","fixture") {
            @Override
            public String structured(String op,String system,String data,ru.whattrump.newsbot.ops.BudgetLedger budget,int output) {
                assertTrue(budget.reserveDeepSeek(op,10,100,100));
                budget.settle(op,4);
                if (op.startsWith("associations-")) return associations;
                try {
                    var id=json.readTree(data).get("newsId").asLong();
                    return """
                            {"newsId":%d,"scores":{"style":80,"formatability":80,"meme":80,"unusual":80,"topic":80,"importance":80},
                            "reasons":{"style":"a","formatability":"b","meme":"c","unusual":"d","topic":"e","importance":"f"},
                            "recommendation":"pass","evidence":["source:1"]}
                            """.formatted(id);
                } catch (Exception e) { throw new IllegalStateException(e); }
            }
        };
        var rss=new ru.whattrump.newsbot.source.RssSourceReader() {
            @Override public java.util.List<ru.whattrump.newsbot.source.SourceItem> read(AppProperties.Source src) {
                var t=LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1);
                var item=new ru.whattrump.newsbot.source.SourceItem("rss","Fixture","ru","1","Новые правила",
                        "Правила изменились","https://example.invalid/flow",null,t);
                return java.util.List.of(item,item,new ru.whattrump.newsbot.source.SourceItem(
                        "rss","Fixture","ru","2","блокировка_фикстуры","Текст","https://example.invalid/rejected",null,t));
            }
        };
        var embeds=new ru.whattrump.newsbot.llm.EmbeddingClient("http://localhost:11434","fixture",false);
        var ingest=new ru.whattrump.newsbot.ingest.IngestService(config,rss,null,
                new ru.whattrump.newsbot.ingest.TopicFilter(config),intake,embeds,runtime);
        var rewind=new ru.whattrump.newsbot.llm.RewriteService(fakeModel,runtime,null) {
            @Override public Result rewrite(News item,java.util.List<String> titles) { return Result.ok("Правила изменились"); }
        };
        var options=new ru.whattrump.newsbot.video.VideoSuggestions(db,runtime,null,false);
        var video=new MediaSnapshot("video",new byte[]{7,21,42});
        var library=new ru.whattrump.newsbot.video.MediaLibrary(db,java.time.Clock.systemUTC());
        library.approve("local",new ru.whattrump.newsbot.video.VideoProvider.Clip("flow",
                        "очередь за справкой скетч",10,null,video.sha256(),null,java.time.Instant.now().plusSeconds(120)),
                "очередь за справкой скетч","разрешение фикстуры");
        var local=new ru.whattrump.newsbot.video.VerifiedVideo("") {
            @Override public MediaSnapshot load(String hash,int seconds) {
                assertEquals(video.sha256(),hash);
                return video;
            }
        };
        var transport=new BotService(config,"",drafts,news,null,null,runtime,ledger,options,local) {
            int message=100;
            @Override public boolean enabled() { return true; }
            @Override public void notifyEditor(String text) {}
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                if (request instanceof com.pengrad.telegrambot.request.EditMessageReplyMarkup) return null;
                try {
                    return (R)new ObjectMapper().setVisibility(PropertyAccessor.FIELD,JsonAutoDetect.Visibility.ANY)
                            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                            .readValue("""
                                    {"ok":true,"result":{"message_id":%d}}
                                    """.formatted(++message),SendResponse.class);
                } catch (Exception e) { throw new IllegalStateException(e); }
            }
        };
        var shadow=new ru.whattrump.newsbot.ranking.ShadowRanker(db);
        var rank=new ru.whattrump.newsbot.ranking.NewsAssessment(db,runtime,editorial,fakeModel,shadow,json,true,100,100);
        var preview=new ru.whattrump.newsbot.pipeline.AssociationPreview(db,
                new ru.whattrump.newsbot.video.AssociationGenerator(fakeModel,json),editorial,json,options,runtime,true,100,100);
        var cycle=new ru.whattrump.newsbot.pipeline.CycleService(config,ingest,
                new ru.whattrump.newsbot.ingest.DedupService(config,news,own,embeds),rewind,
                new ru.whattrump.newsbot.llm.FactValidator(),null,null,transport,null,runtime,news,drafts,
                new ru.whattrump.newsbot.ranking.ShadowReplay(shadow,"",75,75),leases,preview,rank);
        runtime.put("ranker.news.mode","shadow");
        try { assertEquals(1,cycle.runCycle(true)); }
        finally { runtime.clear("ranker.news.mode"); }
        var n=news.findByUrl("https://example.invalid/flow").orElseThrow();
        assertTrue(news.findByUrl("https://example.invalid/rejected").isEmpty());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM shadow_assessments WHERE news_id=?",Integer.class,n.getId()));
        var draft=drafts.findByStatus("sent").stream().filter(x->n.getId().equals(x.getNewsId())).findFirst().orElseThrow();
        String fresh=db.queryForObject("SELECT token FROM moderation_cards WHERE draft_id=?",String.class,draft.getId());
        assertTrue(options.currentAsset(draft.getId()).isPresent());
        assertArrayEquals(video.payload(),ledger.media(draft).payload());
        assertTrue(ledger.advance(draft,fresh,"pub","fixture-confirm"));
        new Publisher(config,transport,drafts,news,own,ledger,tx,runtime,true).publish(draft,"fixture-confirm");
        assertEquals("published",drafts.findById(draft.getId()).orElseThrow().getStatus());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editorial_events WHERE action=?",
                Integer.class,"media-publication/"+draft.getId()));
    }

    @Test void callbackDispatcherRejectsForeignAndOldConfirmation() throws Exception {
        var callbackBot=new BotService(props,"",drafts,news,publisher,null,runtime,ledger,null,null) {
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                return null;
            }
        };
        String token="yes"+d.getId();
        callbackBot.handleCallback(callback("cancel:"+token,8,7,55));
        assertEquals(token,db.queryForObject("SELECT token FROM moderation_cards WHERE draft_id=?",String.class,d.getId()));
        callbackBot.handleCallback(callback("cancel:"+token,7,7,55));
        String current=db.queryForObject("SELECT token FROM moderation_cards WHERE draft_id=?",String.class,d.getId());
        assertNotEquals(token,current);
        callbackBot.handleCallback(callback("pubok:"+token,7,7,55));
        assertEquals(0,calls);
        assertTrue(ledger.beginRevision(d,current,null,null,null));
        assertTrue(ledger.closeStalledRevision(d.getId()));
        assertFalse(ledger.closeStalledRevision(d.getId()));
        assertEquals("recovered",drafts.findById(d.getId()).orElseThrow().getStatus());
        assertEquals("revision_review",news.findById(d.getNewsId()).orElseThrow().getStatus());
        assertEquals(0,calls);
    }

    private com.pengrad.telegrambot.model.CallbackQuery callback(String data,long user,long chat,int message) {
        return new com.google.gson.Gson().fromJson("""
                {"id":"fixture","from":{"id":%d},"message":{"chat":{"id":%d,"type":"private"},
                 "message_id":%d},"data":"%s"}
                """.formatted(user,chat,message,data),com.pengrad.telegrambot.model.CallbackQuery.class);
    }

    @Test void callbackRewriteKeepsAttachedVideo() throws Exception {
        String token="yes"+d.getId();
        assertTrue(ledger.advance(d,token,"cancel","before-attach"));
        var video=new MediaSnapshot("video",new byte[]{7,5,3});
        db.update("""
                INSERT INTO media_assets(provider,external_id,caption,tags,seconds,hash,proof,rights_until,approved)
                VALUES('local',?,'scene','test',10,?,'permission',?,1)
                ""","rewrite-"+d.getId(),video.sha256(),System.currentTimeMillis()+60000);
        Long asset=db.queryForObject("SELECT id FROM media_assets WHERE external_id=?",Long.class,"rewrite-"+d.getId());
        assertTrue(ledger.beginRevision(d,"before-attach",asset,1,video.sha256(),"list-rewrite"));
        d.setImageUrl(null);
        drafts.saveAndFlush(d);
        ledger.bind(d,"rewrite-card",video);
        var cycle=new ru.whattrump.newsbot.pipeline.CycleService(props,null,null,null,null,null,null,
                null,null,runtime,news,drafts,null,leases,null,null) {
            @Override public java.util.Optional<String> rewriteForModeration(News n) {
                return java.util.Optional.of("Переписано");
            }
        };
        var options=new ru.whattrump.newsbot.video.VideoSuggestions(db,runtime,null,false);
        var callbackBot=new BotService(props,"",drafts,news,publisher,cycle,runtime,ledger,options,null) {
            @Override public boolean enabled() { return true; }
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                if (!(request instanceof com.pengrad.telegrambot.request.SendVideo)) return null;
                return (R)new com.google.gson.Gson().fromJson("""
                         {"ok":true,"result":{"message_id":77}}
                         """,SendResponse.class);
            }
        };
        callbackBot.handleCallback(callback("rewrite:rewrite-card",7,7,55));
        var after=drafts.findById(d.getId()).orElseThrow();
        assertEquals("Переписано",after.getText());
        assertEquals(77L,after.getTgMessageId());
        assertArrayEquals(video.payload(),ledger.media(after).payload());
        assertEquals("list-rewrite",options.currentAsset(d.getId()).orElseThrow().version());
        assertNull(ledger.lookup("rewrite-card",7,7,55));
    }

    @Test void videoButtonsRotateTokenAndRespectRejection() throws Exception {
        var files=java.util.List.of(new MediaSnapshot("video",new byte[]{71,51,31}),
                new MediaSnapshot("video",new byte[]{72,52,32}),
                new MediaSnapshot("video",new byte[]{73,53,33}));
        var list="buttons-"+d.getId();
        long until=System.currentTimeMillis()+60000;
        db.update("INSERT INTO video_lists VALUES(?,?,?,?)",list,d.getNewsId(),"video-v1/70",1);
        db.update("INSERT INTO video_list_heads VALUES(?,?)",d.getNewsId(),list);
        for(int position=1;position<=3;position++) {
            String id=list+position;
            db.update("""
                    INSERT INTO media_assets(provider,external_id,caption,tags,seconds,hash,proof,rights_until,approved)
                    VALUES('local',?,'scene','test',10,?,'permission',?,1)
                    """,id,files.get(position-1).sha256(),until);
            var asset=db.queryForObject("SELECT id FROM media_assets WHERE external_id=?",Long.class,id);
            db.update("INSERT INTO video_options VALUES(?,?,'LIBRARY',?,'scene',9000,?)",list,position,asset.toString(),until);
        }
        var options=new ru.whattrump.newsbot.video.VideoSuggestions(db,runtime,null,false);
        var verified=new ru.whattrump.newsbot.video.VerifiedVideo("") {
            @Override public MediaSnapshot load(String hash,int seconds) { return files.stream().filter(f->f.sha256().equals(hash)).findFirst().orElseThrow(); }
        };
        var cycle=new ru.whattrump.newsbot.pipeline.CycleService(props,null,null,null,null,null,null,
                null,null,runtime,news,drafts,null,leases,null,null) {
            @Override public void sendNextDraft() {}
        };
        var safe=new Publisher(props,null,drafts,news,own,ledger,tx,runtime,false);
        var stub=new BotService(props,"",drafts,news,safe,cycle,runtime,ledger,options,verified) {
            int message=55;
            @Override public boolean enabled() { return true; }
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                if (!(request instanceof com.pengrad.telegrambot.request.SendVideo ||
                        request instanceof com.pengrad.telegrambot.request.SendMessage)) return null;
                return (R)new com.google.gson.Gson().fromJson(
                        "{\"ok\":true,\"result\":{\"message_id\":"+(++message)+"}}",SendResponse.class);
            }
        };
        int nextPosition=1;
        for(String action:java.util.List.of("cancel","pub","cancel","nextm","replm","rejm","nextm","nom","rej")) {
            var token=db.queryForObject("SELECT token FROM moderation_cards WHERE draft_id=?",String.class,d.getId());
            int message=drafts.findById(d.getId()).orElseThrow().getTgMessageId().intValue();
            stub.handleCallback(callback(action+":"+token,7,7,message));
            assertNull(ledger.lookup(token,7,7,message),action);
            if ("nextm".equals(action)) {
                assertEquals(nextPosition,options.currentPosition(d.getId()).orElseThrow());
                nextPosition=3; // First file was already shown, second was rejected.
            }
            if ("replm".equals(action)) assertEquals(2,options.currentPosition(d.getId()).orElseThrow());
            if ("rejm".equals(action) || "nom".equals(action)) assertNull(ledger.media(d));
        }
        assertEquals(1,db.queryForObject(
                "SELECT count(*) FROM editorial_events WHERE action LIKE ?",Integer.class,"MEME_REJECT/"+d.getId()+"/%"));
        assertEquals("rejected",drafts.findById(d.getId()).orElseThrow().getStatus());
        assertEquals(0,calls);
    }

    @Test void unmanagedVideoNeverPublishes() {
        var ready="unmanaged"+d.getId();
        ledger.bind(d,ready,new MediaSnapshot("video",new byte[]{4,5,6}));
        assertTrue(ledger.advance(d,ready,"pub","confirm-unmanaged"));
        publisher.publish(d,"confirm-unmanaged");
        assertEquals(0,calls);
    }

    @Test void mediaRevisionInvalidatesButtonsAndChecksRightsAgain() throws Exception {
        var photoToken="yes"+d.getId();
        var ready="ready"+d.getId();
        assertTrue(ledger.advance(d,photoToken,"cancel",ready));
        var video=new MediaSnapshot("video",new byte[]{7,8,9});
        db.update("""
                INSERT INTO media_assets(provider,external_id,caption,tags,seconds,hash,proof,rights_until,approved)
                VALUES('local',?,'scene','test',10,?,'permission',?,1)
                ""","media-"+d.getId(),video.sha256(),System.currentTimeMillis()+60000);
        Long asset=db.queryForObject("SELECT id FROM media_assets WHERE external_id=?",Long.class,"media-"+d.getId());
        assertTrue(ledger.beginRevision(d,ready,asset,1,video.sha256()));
        assertFalse(ledger.beginRevision(d,ready,asset,1,video.sha256()));
        assertNull(ledger.lookup(ready,7,7,55));
        d.setImageUrl(null);
        d.setTgMessageId(59L);
        drafts.saveAndFlush(d);
        ledger.bind(d,"v2"+d.getId(),video);
        assertTrue(ledger.advance(d,"v2"+d.getId(),"pub","confirm"+d.getId()));
        db.update("UPDATE media_assets SET approved=0 WHERE id=?",asset);
        publisher.publish(d,"confirm"+d.getId());
        assertEquals(0,calls);
        db.update("UPDATE media_assets SET approved=1 WHERE id=?",asset);
        response = new ObjectMapper().setVisibility(PropertyAccessor.FIELD,JsonAutoDetect.Visibility.ANY)
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .readValue("{\"ok\":true,\"result\":{\"message_id\":82}}",SendResponse.class);
        publisher.publish(d,"confirm"+d.getId());
        assertEquals(1,calls);
        assertEquals("published",state());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM media_usage WHERE asset=?",Integer.class,asset));
    }

    @Test
    void delivery() throws Exception {
        response = new ObjectMapper().setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .readValue("{\"ok\":true,\"result\":{\"message_id\":81}}",SendResponse.class);
        assertEquals("admin", runtime.publishMode());
        publisher.publish(d,"yes"+d.getId());
        publisher.publish(d,"yes"+d.getId());
        assertEquals(1,calls);
        assertEquals("published",state());
        assertEquals(81L,drafts.findById(d.getId()).orElseThrow().getChannelMessageId());
        assertTrue(own.existsByMessageId(81L));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editorial_events WHERE kind='NEWS_APPROVE' AND action=?",Integer.class,"NEWS_APPROVE/"+d.getId()));
        assertEquals("published",news.findById(d.getNewsId()).orElseThrow().getStatus());
    }

    @Test
    void pauseAndLostResponse() {
        runtime.put(RuntimeSettings.PAUSED,"true");
        try {
            publisher.publish(d,"yes"+d.getId());
            assertEquals(0,calls);
        } finally {
            runtime.clear(RuntimeSettings.PAUSED);
        }
        publisher.publish(d,"yes"+d.getId());
        publisher.publish(d,"yes"+d.getId());
        assertEquals(1,calls);
        assertEquals("unknown",state());
    }
}

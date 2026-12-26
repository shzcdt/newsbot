package ru.whattrump.newsbot.video;

import com.pengrad.telegrambot.request.BaseRequest;
import com.pengrad.telegrambot.response.BaseResponse;
import com.pengrad.telegrambot.response.SendResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.bot.Publisher;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.ranking.Policies;
import ru.whattrump.newsbot.store.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
        "bot.token=", "deepseek.api-key=", "app.editor-chat-id=7", "app.channel-username=fixture",
        "app.cycle-cron=-", "app.ingest-cron=-", "app.digest-cron=-", "app.backup-cron=-",
        "app.publish-enabled=false", "app.publish-mode=admin", "app.dedup.embeddings=false"})
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class VideoDeliveryFlowTest {
    @TempDir static Path dir;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",()->"jdbc:sqlite:"+dir.resolve("video-flow.db"));
    }

    @Autowired JdbcTemplate db;
    @Autowired AppProperties props;
    @Autowired RuntimeSettings runtime;
    @Autowired DraftRepository drafts;
    @Autowired NewsRepository news;
    @Autowired PublicationLedger ledger;
    @Autowired Publisher publisher;

    @Test void newTikTokFileIsValidatedRegisteredAndSentAsEditorVideo() throws Exception {
        byte[] fixture=mp4Fixture(1);
        var sent=runFlow("tiktok-ok",List.of(provider(VideoProvider.Source.TIKTOK,List.of(
                tiktok("123456","https://v16-webapp.tiktok.com/download.mp4?fixture=1",true)))),
                (url,path)->Files.write(path,fixture),(id)->null);
        assertVideoSent(sent,fixture);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='tiktok' AND approved=0 AND preview_allowed=1",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='tiktok' AND approved=1",Integer.class));
        assertEquals("editor preview only; public rights not established",db.queryForObject(
                "SELECT proof FROM media_assets WHERE provider='tiktok' AND external_id='123456'",String.class));
    }

    @Test void editorCardArrivesWhenTheSearchProviderFails() throws Exception {
        var unavailable=new VideoProvider() {
            public Source source() { return Source.TIKTOK; }
            public List<Clip> search(String phrase) { throw new IllegalStateException("fixture timeout"); }
        };
        var sent=runFlow("search-failed",List.of(unavailable),
                (url,path)->fail("No video download after search failure"),id->null);
        assertEquals(1,sent.size());
        var card=assertInstanceOf(com.pengrad.telegrambot.request.SendMessage.class,sent.getFirst());
        assertTrue(card.getParameters().containsKey("reply_markup"));
        assertEquals("sent",db.queryForObject("""
                SELECT d.status FROM drafts d JOIN news n ON n.id=d.news_id WHERE n.hash='search-failed'
                """,String.class));
    }

    @Test void editorDoesNotReceiveTheSameVideoFileOnTheNextNewsItem() throws Exception {
        byte[] fixture=mp4Fixture(4);
        var first=provider(VideoProvider.Source.TIKTOK,List.of(
                tiktok("123460","https://v16-webapp.tiktok.com/first.mp4",true)));
        var next=provider(VideoProvider.Source.TIKTOK,List.of(
                tiktok("123461","https://v16-webapp.tiktok.com/second.mp4",true)));
        assertVideoSent(runFlow("first-video",List.of(first),(url,path)->Files.write(path,fixture),id->null),fixture);
        var sent=runFlow("same-video",List.of(next),(url,path)->Files.write(path,fixture),id->null);
        assertEquals(1,sent.size());
        assertInstanceOf(com.pengrad.telegrambot.request.SendMessage.class,sent.getFirst());
    }

    @Test void emptyTikTokUrlFallsThroughToYouTubeFileAndSendsEditorVideo() throws Exception {
        byte[] fixture=mp4Fixture(2);
        db.update("""
                INSERT INTO media_assets(provider,external_id,caption,tags,seconds,proof,rights_until,
                    approved,preview_allowed,preview_until) VALUES('youtube','abcdefghijk','reaction scene','',12,
                    'youtube-file-permission:fixture-owner',0,0,1,?)
                """,System.currentTimeMillis()+3600_000);
        var sent=runFlow("youtube-fallback",List.of(
                provider(VideoProvider.Source.TIKTOK,List.of(tiktok("123457",null,true))),
                provider(VideoProvider.Source.YOUTUBE,List.of(new VideoProvider.Clip("abcdefghijk","reaction scene",12,null,null,null,null)))),
                (url,path)->{ throw new AssertionError("TikTok with an empty downloadUrl must not start a download"); },
                id->{ var file=dir.resolve("youtube-fixture-"+id+".mp4"); Files.write(file,fixture); return file; });
        assertVideoSent(sent,fixture);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='youtube' AND approved=0 AND preview_allowed=1",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='youtube' AND approved=1",Integer.class));
    }

    @Test void selectedTikTokCandidateIsEnrichedByScrapingMonkeyBeforeFileDownload() throws Exception {
        String id="123459";
        String sourceUrl="https://www.tiktok.com/@demo/video/"+id;
        byte[] fixture=mp4Fixture(3);
        var metadataHttp=new MetadataHttp() {
            @Override com.fasterxml.jackson.databind.JsonNode request(String url,String header,String credential,Object body) {
                var json=new com.fasterxml.jackson.databind.ObjectMapper();
                if (body!=null) return json.valueToTree(java.util.Map.of("data",java.util.Map.of("id","sm-e2e","status","RUNNING")));
                if (url.contains("/actor-runs/")) return json.valueToTree(java.util.Map.of("data",java.util.Map.of(
                        "id","sm-e2e","status","SUCCEEDED","defaultDatasetId","sm-e2e-data","usageTotalUsd",0.0025,
                        "pricingInfo",java.util.Map.of("pricingModel","PAY_PER_EVENT"))));
                return json.valueToTree(List.of(java.util.Map.ofEntries(
                        java.util.Map.entry("resultType","video"),java.util.Map.entry("mediaType","video"),
                        java.util.Map.entry("id",id),java.util.Map.entry("url",sourceUrl),
                        java.util.Map.entry("username","demo"),java.util.Map.entry("availability","public"),
                        java.util.Map.entry("isPrivate",false),java.util.Map.entry("isSecret",false),
                        java.util.Map.entry("durationSeconds",12),
                        java.util.Map.entry("downloadUrl","https://v16-webapp.tiktok.com/scrapingmonkey-file.mp4"),
                        java.util.Map.entry("downloadEnabled",true))));
            }
        };
        var metadata=new ScrapingMonkeyTikTokMetadata(db,metadataHttp,"fixture-token",10_000);
        var sent=runFlow("scrapingmonkey-enrichment",List.of(provider(VideoProvider.Source.TIKTOK,
                List.of(tiktok(id,null,false)))),(url,path)->{
                    assertEquals("https://v16-webapp.tiktok.com/scrapingmonkey-file.mp4",url);
                    Files.write(path,fixture);
                },found->null,metadata);
        assertVideoSent(sent,fixture);
        assertEquals(2500,db.queryForObject("SELECT actual FROM api_usage WHERE provider='apify-scrapingmonkey'",Integer.class));
    }

    @Test void whenNeitherProviderReturnsAFileEditorGetsTextAndDiagnosticIsLogged(
            org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var sent=runFlow("no-file",List.of(
                provider(VideoProvider.Source.TIKTOK,List.of(tiktok("123458",null,true))),
                provider(VideoProvider.Source.YOUTUBE,List.of(new VideoProvider.Clip("abcdefghijl","reaction scene",12,null,null,null,null)))),
                (url,path)->{ throw new AssertionError("No TikTok URL should be fetched"); },id->null);
        assertFalse(sent.stream().anyMatch(com.pengrad.telegrambot.request.SendVideo.class::isInstance));
        assertTrue(sent.stream().anyMatch(com.pengrad.telegrambot.request.SendMessage.class::isInstance));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM media_assets WHERE external_id IN ('123458','abcdefghijl') AND preview_allowed=1",Integer.class));
        assertTrue(output.getAll().contains("Missing/invalid direct downloadUrl"));
        assertTrue(output.getAll().contains("Нет подтверждения прав на получение файла YouTube"));
    }

    private List<BaseRequest<?,?>> runFlow(String key,List<VideoProvider> providers,
            VerifiedVideo.DirectDownloader direct,FinderDownload youtubeDownload) throws Exception {
        return runFlow(key,providers,direct,youtubeDownload,null);
    }

    private List<BaseRequest<?,?>> runFlow(String key,List<VideoProvider> providers,
            VerifiedVideo.DirectDownloader direct,FinderDownload youtubeDownload,
            ScrapingMonkeyTikTokMetadata metadata) throws Exception {
        String article="article-"+key;
        var item=new News();
        item.setTitle("reaction scene"); item.setText("Fixture story"); item.setUrl("https://example.invalid/"+key);
        item.setHash(key); item.setStatus("new"); item.setCreatedAt(LocalDateTime.now());
        News savedNews=news.save(item);

        Path mediaDir=dir.resolve("approved-"+key);
        var verified=new VerifiedVideo(mediaDir.toString(),true,true,true,direct,
                (bytes,seconds)->seconds==12 && hasFtyp(bytes));
        VideoFinder finder=new VideoFinder(null) {
            @Override public Path downloadById(String id) { try { return youtubeDownload.download(id); }
                catch (IOException failure) { throw new IllegalStateException(failure); } }
        };
        var suggestions=new VideoSuggestions(db,runtime,finder,true);
        ReflectionTestUtils.setField(suggestions,"verified",verified);
        if (metadata!=null) {
            suggestions.configureScrapingMonkey(metadata);
            ReflectionTestUtils.setField(suggestions,"scrapingMonkeyEnabled",true);
            ReflectionTestUtils.setField(suggestions,"scrapingMonkeyLimit",10_000L);
        }
        suggestions.save(savedNews.getId(),List.of("reaction"),providers,Policies.VIDEO1);

        var draft=new Draft();
        draft.setNewsId(savedNews.getId()); draft.setText("Редакторский текст: reaction scene");
        draft.setStatus("new"); draft.setCreatedAt(LocalDateTime.now());
        drafts.saveAndFlush(draft);
        var requests=new ArrayList<BaseRequest<?,?>>();
        var bot=new BotService(props,"",drafts,news,publisher,null,runtime,ledger,suggestions,verified) {
            @Override public boolean enabled() { return true; }
            @Override public void notifyEditor(String text) { }
            @Override public <T extends BaseRequest<T,R>,R extends BaseResponse> R execute(BaseRequest<T,R> request) {
                requests.add(request);
                return (R)new com.google.gson.Gson().fromJson("{\"ok\":true,\"result\":{\"message_id\":77}}",SendResponse.class);
            }
        };
        bot.sendDraft(draft,savedNews);
        return requests;
    }

    private void assertVideoSent(List<BaseRequest<?,?>> sent,byte[] fixture) {
        var video=sent.stream().filter(com.pengrad.telegrambot.request.SendVideo.class::isInstance)
                .map(com.pengrad.telegrambot.request.SendVideo.class::cast).findFirst().orElseThrow();
        assertEquals(7L,video.getParameters().get("chat_id"));
        assertTrue(video.getParameters().get("caption").toString().contains("Редакторский текст"));
        assertTrue(video.getParameters().containsKey("video"));
        assertEquals(fixture.length,db.queryForObject("SELECT length(payload) FROM moderation_media WHERE kind='video' ORDER BY draft_id DESC LIMIT 1",Integer.class));
        Long draftId=db.queryForObject("SELECT draft_id FROM moderation_media WHERE kind='video' ORDER BY draft_id DESC LIMIT 1",Long.class);
        assertFalse(ledger.hasApprovedVideo(draftId),"editor-preview-only media must not pass the public Publisher gate");
    }

    private VideoProvider provider(VideoProvider.Source source,List<VideoProvider.Clip> clips) {
        return new VideoProvider() {
            @Override public Source source() { return source; }
            @Override public List<Clip> search(String phrase) { return clips; }
        };
    }

    private VideoProvider.Clip tiktok(String id,String downloadUrl,boolean enabled) {
        return new VideoProvider.Clip(id,"https://www.tiktok.com/@demo/video/"+id+" reaction scene",12,null,
                null,null,null,downloadUrl,enabled);
    }

    private static byte[] mp4Fixture(int marker) { return new byte[]{0,0,0,24,'f','t','y','p',(byte)marker,2,3,4}; }
    private static boolean hasFtyp(byte[] bytes) { return bytes.length>=8 && bytes[4]=='f' && bytes[5]=='t' && bytes[6]=='y' && bytes[7]=='p'; }
    @FunctionalInterface interface FinderDownload { Path download(String id) throws IOException; }
}

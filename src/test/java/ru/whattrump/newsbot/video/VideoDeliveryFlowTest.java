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
    }

    @Test void emptyTikTokUrlFallsThroughToYouTubeFileAndSendsEditorVideo() throws Exception {
        byte[] fixture=mp4Fixture(2);
        var sent=runFlow("youtube-fallback",List.of(
                provider(VideoProvider.Source.TIKTOK,List.of(tiktok("123457",null,true))),
                provider(VideoProvider.Source.YOUTUBE,List.of(new VideoProvider.Clip("abcdefghijk","reaction scene",12,null,null,null,null)))),
                (url,path)->{ throw new AssertionError("TikTok with an empty downloadUrl must not start a download"); },
                id->{ var file=dir.resolve("youtube-fixture-"+id+".mp4"); Files.write(file,fixture); return file; });
        assertVideoSent(sent,fixture);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='youtube' AND approved=0 AND preview_allowed=1",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM media_assets WHERE provider='youtube' AND approved=1",Integer.class));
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
        assertTrue(output.getAll().contains("YouTube downloader returned no file"));
    }

    private List<BaseRequest<?,?>> runFlow(String key,List<VideoProvider> providers,
            VerifiedVideo.DirectDownloader direct,FinderDownload youtubeDownload) throws Exception {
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

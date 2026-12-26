package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SearxngTikTokSearchTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void keepsCanonicalPublicVideoLinksAndDeduplicatesById() throws Exception {
        var clips = SearxngTikTokSearch.parse(json.readTree("""
                {"results":[
                  {"url":"https://tiktok.com/@author/video/123456?tracking=1","title":"Сценка"},
                  {"url":"https://www.tiktok.com/@other/video/123456"},
                  {"url":"https://www.tiktok.com.bad.invalid/@author/video/999999"},
                  {"url":"https://www.tiktok.com/@author"},
                  {"url":"https://person@www.tiktok.com/@author/video/999999"}
                ]}
                """));
        assertEquals(1,clips.size());
        assertTrue(ApprovedTikTok.sourceMatchesClip(clips.getFirst()));
        assertEquals("https://www.tiktok.com/@author/video/123456 | caption=Сценка",clips.getFirst().caption());
    }

    @Test void sendsOneSearchWithoutCredentialsAndReportsBlockedEngine() throws Exception {
        var blocked = json.readTree("""
                {"results":[],"unresponsive_engines":[["duckduckgo","CAPTCHA"]]}
                """);
        var search = new SearxngTikTokSearch("http://searxng:8080",new MetadataHttp() {
            @Override com.fasterxml.jackson.databind.JsonNode request(String url,String header,String credential,Object body) {
                assertTrue(url.startsWith("http://searxng:8080/search?q=site%3Atiktok.com+"));
                assertTrue(url.endsWith("&format=json&language=ru-RU&engines=bing+videos"));
                assertNull(header);
                assertNull(credential);
                assertNull(body);
                return blocked;
            }
        });
        assertThrows(IllegalStateException.class, () -> search.searchBatch(
                List.of("снег и водитель", "ещё один запрос"), "bing videos"));
    }
    @Test void bingContinuesPastEmptyResultsWithAtMostFourDistinctPhrases() throws Exception {
        var requests = new ArrayList<String>();
        var empty = json.readTree("{\"results\":[]}");
        var result = json.readTree("""
                {"results":[{"url":"https://www.tiktok.com/@author/video/123456"}]}
                """);
        var search = new SearxngTikTokSearch("http://searxng:8080",new MetadataHttp() {
            @Override com.fasterxml.jackson.databind.JsonNode request(String url,String header,String credential,Object body) {
                requests.add(url);
                return requests.size() > 1 ? result : empty;
            }
        });
        var batch = search.searchBatch(List.of("очередь русский скетч", "очередь скетч",
                "подарки русская реакция", "баня", "новогодний рынок"), "bing videos");
        assertEquals(4,batch.attempts());
        assertEquals(1,batch.clips().size());
        assertTrue(java.net.URLDecoder.decode(requests.getFirst(), java.nio.charset.StandardCharsets.UTF_8)
                .contains("очередь скетч"));
    }
    @Test void productionBingRequiresEditorModeAndAnExplicitIndexFlag() {
        var settings = org.mockito.Mockito.mock(ru.whattrump.newsbot.ops.RuntimeSettings.class);
        var suggestions = new VideoSuggestions(null,settings,null,false);
        org.mockito.Mockito.when(settings.publishMode()).thenReturn("admin");
        set(suggestions,"verified",org.mockito.Mockito.mock(VerifiedVideo.class));
        set(suggestions,"semantic",org.mockito.Mockito.mock(BatchVideoRanker.class));
        set(suggestions,"indexedDownload",true);
        set(suggestions,"indexedPreview",true);
        set(suggestions,"searxngUrl","http://searxng:8080");
        assertFalse(suggestions.bingVideoSearchActive());
        set(suggestions,"tikTokIndex",true);
        assertTrue(suggestions.bingVideoSearchActive());
        org.mockito.Mockito.when(settings.publishMode()).thenReturn("manual");
        assertFalse(suggestions.bingVideoSearchActive());
        org.mockito.Mockito.when(settings.publishMode()).thenReturn("admin");
        set(suggestions,"steadyfetch",true);
        assertFalse(suggestions.bingVideoSearchActive());
    }

    private static void set(VideoSuggestions suggestions,String field,Object value) {
        org.springframework.test.util.ReflectionTestUtils.setField(suggestions,field,value);
    }
}

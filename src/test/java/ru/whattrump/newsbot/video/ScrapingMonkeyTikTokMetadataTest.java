package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.SchemaMigrator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScrapingMonkeyTikTokMetadataTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate db;

    @BeforeEach void setup() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("pilot.db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        db.execute("CREATE TABLE settings(name TEXT PRIMARY KEY,value TEXT,updated_at TEXT)");
        new SchemaMigrator(db).migrate();
    }

    @Test void enrichesSelectedSteadyfetchShapeUsingScrapingMonkeyDocumentedVideoShape() {
        String id = "7412345678901234567";
        String sourceUrl = "https://www.tiktok.com/@creator/video/" + id;
        var calls = new ArrayList<String>();
        MetadataHttp fixture = new MetadataHttp() {
            @Override JsonNode request(String url, String header, String credential, Object body) {
                assertEquals("Authorization", header);
                assertEquals("Bearer fixture-token", credential);
                calls.add(url);
                if (body != null) {
                    assertTrue(url.contains("acts/scrapingmonkey~tiktok-scraper/runs?maxTotalChargeUsd=0.01"));
                    assertEquals("video", ((Map<?, ?>) body).get("mode"));
                    assertEquals(List.of(Map.of("url", sourceUrl)), ((Map<?, ?>) body).get("startUrls"));
                    return json.valueToTree(Map.of("data", Map.of("id", "sm-run-1", "status", "RUNNING")));
                }
                if (url.contains("/actor-runs/")) return json.valueToTree(Map.of("data", Map.of(
                        "id", "sm-run-1", "status", "SUCCEEDED", "defaultDatasetId", "sm-dataset-1",
                        "usageTotalUsd", 0.0025, "pricingInfo", Map.of("pricingModel", "PAY_PER_EVENT"))));
                return json.valueToTree(List.of(Map.ofEntries(
                        Map.entry("recordType", "media"), Map.entry("resultType", "video"),
                        Map.entry("id", id), Map.entry("url", sourceUrl), Map.entry("username", "creator"),
                        Map.entry("availability", "public"), Map.entry("isPrivate", false),
                        Map.entry("isSecret", false), Map.entry("mediaType", "video"),
                        Map.entry("durationSeconds", 21), Map.entry("format", "mp4"),
                        Map.entry("videoUrl", "https://v16-webapp.tiktok.com/play.mp4"),
                        Map.entry("downloadUrl", "https://v16-webapp.tiktok.com/download.mp4"),
                        Map.entry("downloadEnabled", true), Map.entry("viewsCount", 3200000))));
            }
        };

        // Steadyfetch search rows use videoId/authorHandle/videoUrl; ScrapingMonkey details use id/username/url.
        var steadyfetchRow = json.createObjectNode().put("videoId", id).put("authorHandle", "creator")
                .put("videoUrl", sourceUrl).put("durationSeconds", 12).put("caption", "reaction");
        var selected = TikTokVideoProvider.parse(steadyfetchRow).orElseThrow();
        assertNull(selected.downloadUrl());

        var enriched = new ScrapingMonkeyTikTokMetadata(db, fixture, "fixture-token", 10_000).enrich(selected, 19);
        assertEquals(id, enriched.id());
        assertEquals(21, enriched.seconds());
        assertTrue(enriched.downloadEnabled());
        assertEquals("https://v16-webapp.tiktok.com/download.mp4", enriched.downloadUrl());
        assertEquals(3, calls.size());
        assertEquals(2500, db.queryForObject("SELECT actual FROM api_usage WHERE provider='apify-scrapingmonkey'", Integer.class));
    }

    @Test void rejectsFalseOrUnknownPermissionAndMismatchedCandidate() throws Exception {
        String id = "7412345678901234567";
        var selected = TikTokVideoProvider.parse(json.createObjectNode().put("videoId", id)
                .put("authorHandle", "creator").put("videoUrl", "https://www.tiktok.com/@creator/video/" + id)
                .put("durationSeconds", 12)).orElseThrow();
        JsonNode denied = json.readTree("""
                {"resultType":"video","mediaType":"video","id":"7412345678901234567",
                 "url":"https://www.tiktok.com/@creator/video/7412345678901234567","username":"creator",
                 "availability":"public","isPrivate":false,"isSecret":false,"durationSeconds":21,
                 "downloadUrl":"https://v16-webapp.tiktok.com/download.mp4","downloadEnabled":false}
                """);
        assertThrows(IllegalStateException.class, () -> ScrapingMonkeyTikTokMetadata.merge(selected, denied));
        var mismatched = denied.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) mismatched).put("downloadEnabled", true).put("id", "7412345678901234568");
        assertThrows(IllegalStateException.class, () -> ScrapingMonkeyTikTokMetadata.merge(selected, mismatched));
    }

    @Test void keepsDownloadPermissionWhenProviderHasNoDirectUrlForAuthorizedFileProvider() throws Exception {
        String id="7412345678901234567", source="https://www.tiktok.com/@creator/video/"+id;
        var selected=TikTokVideoProvider.parse(json.createObjectNode().put("videoId",id)
                .put("authorHandle","creator").put("videoUrl",source).put("durationSeconds",12)).orElseThrow();
        JsonNode row=json.readTree("""
                {"resultType":"video","mediaType":"video","id":"7412345678901234567",
                 "url":"https://www.tiktok.com/@creator/video/7412345678901234567","username":"creator",
                 "availability":"public","isPrivate":false,"isSecret":false,"durationSeconds":12,
                 "downloadUrl":"","downloadEnabled":true}
                """);
        var clip=ScrapingMonkeyTikTokMetadata.merge(selected,row);
        assertTrue(clip.downloadEnabled());
        assertNull(clip.downloadUrl());
        assertTrue(clip.caption().contains("ScrapingMonkey author=@creator"));
    }
}

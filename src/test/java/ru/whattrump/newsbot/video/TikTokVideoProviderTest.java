package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TikTokVideoProviderTest {
    @TempDir Path temp;
    JdbcTemplate db;
    final ObjectMapper json=new ObjectMapper();
    int starts;
    boolean pending;
    Object keywords;
    final MetadataHttp http=new MetadataHttp() {
        @Override JsonNode request(String url,String header,String credential,Object body) {
            assertEquals("Authorization",header);
            if (body!=null) {
                starts++;
                keywords=((Map<?,?>)body).get("keywords");
                String chargeCap=url.substring(url.indexOf("maxTotalChargeUsd=")+"maxTotalChargeUsd=".length()).split("&",2)[0];
                assertTrue(Double.parseDouble(chargeCap)>0 && Double.parseDouble(chargeCap)<=0.15);
                assertEquals(false,((Map<?,?>)body).get("transcripts"));
                assertEquals(10,((Map<?,?>)body).get("maxResults"));
                return json.valueToTree(Map.of("data",Map.of("id","run1","status","RUNNING")));
            }
            if (url.contains("/actor-runs/")) {
                if (pending) throw new IllegalStateException("timeout");
                return json.valueToTree(Map.of("data",Map.of("id","run1","status","SUCCEEDED",
                        "defaultDatasetId","items","usageTotalUsd",0.0065,
                        "pricingInfo",Map.of("pricingModel","PAY_PER_EVENT"))));
            }
            assertTrue(url.endsWith("items?clean=true&limit=10"));
            return json.valueToTree(List.of(Map.of("videoId","123456","authorHandle","demo",
                    "videoUrl","https://www.tiktok.com/@demo/video/123456","caption","реакция",
                    "durationSeconds",12,"transcript","forbidden","musicTitle","sound"),
                    Map.of("videoId","987654","videoUrl","https://invalid.example/")));
        }
    };

    @BeforeEach void setup() {
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("pilot.db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        db.execute("CREATE TABLE settings(name TEXT PRIMARY KEY,value TEXT,updated_at TEXT)");
        new SchemaMigrator(db).migrate();
    }

    @Test void settleAndRefuseRepeat() {
        var client=new TikTokVideoProvider(db,http,"fixture",1,50_000);
        var clip=client.search("react").getFirst();
        assertNull(clip.views());
        assertNull(clip.rightsUntil());
        assertTrue(clip.caption().contains("sound"));
        assertFalse(clip.caption().contains("forbidden"));
        assertEquals(6500,db.queryForObject("SELECT actual FROM api_usage",Long.class));
        assertThrows(IllegalStateException.class,()->client.search("react"));
        assertThrows(IllegalStateException.class,()->client.search("ещё"));
        assertEquals(1,starts);
    }

    @Test void autonomousSearchBatchesQueriesAndReservesOnlyOncePerNews() {
        var client=new TikTokVideoProvider(db,http,"fixture",1,100_000,100_000);
        var queries=List.of("реакция водителя","чистим машину от снега");
        assertThrows(IllegalStateException.class,()->client.searchBatch(List.of()));
        assertEquals(1,client.searchBatch(queries).size());
        assertEquals(queries,keywords);
        assertEquals(1,client.searchBatch(List.of("другая фраза")).size());
        assertEquals(1,starts);
        assertEquals(6500,db.queryForObject("SELECT actual FROM api_usage",Long.class));
    }

    @Test void settledRunCanBeReadAgainWithoutAnotherActorOrReservation() {
        var client=new TikTokVideoProvider(db,http,"fixture",1,100_000,100_000);
        assertEquals(1,client.searchBatch(List.of("очередь скетч")).size());
        assertEquals(6500,db.queryForObject("SELECT actual FROM api_usage",Long.class));
        assertEquals(1,client.searchBatch(List.of("очередь скетч")).size());
        assertEquals(1,starts);
        assertEquals(6500,db.queryForObject("SELECT actual FROM api_usage",Long.class));
    }

    @Test void autonomousTimeoutRetainsReservationAndBlocksNextNews() {
        pending=true;
        var first=new TikTokVideoProvider(db,http,"fixture",1,100_000,100_000);
        var next=new TikTokVideoProvider(db,http,"fixture",2,100_000,100_000);
        assertThrows(IllegalStateException.class,()->first.searchBatch(List.of("первая фраза")));
        assertThrows(IllegalStateException.class,()->next.searchBatch(List.of("вторая фраза")));
        assertEquals(1,starts);
        assertEquals(100_000,db.queryForObject("SELECT reserved FROM api_usage WHERE actual IS NULL",Long.class));
    }

    @Test void resumesTheSameRunAfterAnEarlyPollTimeoutWithoutStartingAnActorAgain() {
        pending=true;
        var client=new TikTokVideoProvider(db,http,"fixture",1,100_000,100_000);
        assertThrows(IllegalStateException.class,()->client.searchBatch(List.of("очередь скетч")));
        assertEquals(1,starts);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM api_usage WHERE actual IS NULL",Integer.class));

        pending=false;
        var resumed=client.searchBatch(List.of("очередь скетч"));
        assertEquals(1,resumed.size());
        assertEquals(1,starts);
        assertEquals(6500,db.queryForObject("SELECT actual FROM api_usage",Long.class));
    }

    @Test void uncertainBlocksAfterRestart() {
        pending=true;
        var client=new TikTokVideoProvider(db,http,"fixture",1,100000);
        assertThrows(IllegalStateException.class,()->client.search("первая фраза"));
        assertEquals("run1",db.queryForObject("SELECT value FROM settings WHERE name LIKE 'apify.run.%'",String.class));
        var restarted=new TikTokVideoProvider(db,http,"fixture",2,100000);
        assertThrows(IllegalStateException.class,()->restarted.search("second phrase"));
        assertEquals(1,starts);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM api_usage WHERE actual IS NULL",Integer.class));
    }

    @Test void missingKeyFailsClosed() {
        var client=new TikTokVideoProvider(db,http,null,1,6500);
        assertThrows(IllegalStateException.class,()->client.search("реакция"));
        assertEquals(0,starts);
    }

    @Test void metadataOnlyFallsBackAndUsesCache() {
        var settings=org.mockito.Mockito.mock(ru.whattrump.newsbot.ops.RuntimeSettings.class);
        var suggestions=new VideoSuggestions(db,settings,null,false);
        var calls=new ArrayList<String>();
        VideoProvider tiktok=new TikTokVideoProvider(db,http,"fixture",1,100000);
        VideoProvider youtube=new VideoProvider() {
            public Source source() { return Source.YOUTUBE; }
            public List<Clip> search(String phrase) {
                assertEquals(1,starts);
                calls.add(phrase);
                return List.of(new Clip("abcdefghijk","реакция",15,null,null,null,null));
            }
        };
        var providers=List.of(tiktok,youtube);
        for (int i=0;i<2;i++) {
            suggestions.save(1,List.of("реакция"),providers,ru.whattrump.newsbot.ranking.Policies.VIDEO1);
        }
        assertEquals(1,starts);
        assertEquals(List.of("реакция","реакция"),calls);
        assertEquals(2,db.queryForObject("SELECT count(*) FROM video_lists",Integer.class));
        assertEquals(2,db.queryForObject("""
                SELECT count(*) FROM video_options JOIN video_list_heads USING(version) WHERE rights_until=0
                """,Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM media_assets",Integer.class));
    }

    @Test void youtubeDetailsOnlyForMatchingIds() {
        var fake=new MetadataHttp() {
            @Override JsonNode request(String url,String header,String credential,Object body) {
                assertEquals("X-Goog-Api-Key",header);
                assertNull(body);
                if (url.contains("/search?")) return json.valueToTree(Map.of("items",List.of(
                        Map.of("id",Map.of("videoId","abcdefghijk")))));
                assertTrue(url.endsWith("ids=abcdefghijk") || url.endsWith("id=abcdefghijk"));
                return json.valueToTree(Map.of("items",List.of(Map.of("id","abcdefghijk",
                        "snippet",Map.of("title","reaction"),"contentDetails",Map.of("duration","PT12S")))));
            }
        };
        var clip=new YouTubeDataProvider(fake,"fixture").search("reaction").getFirst();
        assertEquals(12,clip.seconds());
        assertNull(clip.views());
        assertNull(clip.rightsUntil());
    }
    @Test void durationLimitIncludes200ButRejectsFractionAboveIt() {
        var row=json.createObjectNode().put("videoId","123456").put("authorHandle","demo")
                .put("videoUrl","https://www.tiktok.com/@demo/video/123456");
        assertEquals(200,TikTokVideoProvider.parse(row.put("durationSeconds",200)).orElseThrow().seconds());
        assertTrue(TikTokVideoProvider.parse(row.put("durationSeconds",200.1)).isEmpty());
    }

    @Test void parserRetainsDirectDownloadPermissionSeparatelyFromPlaybackUrl() {
        var row=json.createObjectNode().put("videoId","123456").put("authorHandle","demo")
                .put("videoUrl","https://www.tiktok.com/@demo/video/123456")
                .put("downloadUrl","https://v16-webapp.tiktok.com/download.mp4")
                .put("downloadEnabled",true).put("durationSeconds",12);
        var clip=TikTokVideoProvider.parse(row).orElseThrow();
        assertEquals("https://v16-webapp.tiktok.com/download.mp4",clip.downloadUrl());
        assertTrue(clip.downloadEnabled());

        row.put("downloadEnabled",false);
        var disabled=TikTokVideoProvider.parse(row).orElseThrow();
        assertFalse(disabled.downloadEnabled());
        assertEquals("https://v16-webapp.tiktok.com/download.mp4",disabled.downloadUrl());
    }
}

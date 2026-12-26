package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.whattrump.newsbot.ops.SchemaMigrator;
import ru.whattrump.newsbot.store.MediaSnapshot;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ApifyTikTokFileProviderTest {
    @TempDir Path temp;
    private final ObjectMapper json=new ObjectMapper();
    private JdbcTemplate db;

    @BeforeEach void setup() {
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:"+temp.resolve("pilot.db")));
        db.execute("CREATE TABLE drafts(id INTEGER PRIMARY KEY)");
        db.execute("CREATE TABLE settings(name TEXT PRIMARY KEY,value TEXT,updated_at TEXT)");
        new SchemaMigrator(db).migrate();
    }

    @Test void retrievesDocumentedActorKvFileAndVerifiesBytesBeforeStoring() throws Exception {
        String id="7412345678901234567", source="https://www.tiktok.com/@creator/video/"+id;
        byte[] fixture={0,0,0,24,'f','t','y','p',1,2,3,4};
        String hash=new MediaSnapshot("video",fixture).sha256();
        var calls=new ArrayList<String>();
        MetadataHttp api=new MetadataHttp() {
            @Override JsonNode request(String url,String header,String credential,Object body) {
                assertEquals("Authorization",header); assertEquals("Bearer fixture-token",credential); calls.add(url);
                if (body!=null) {
                    assertTrue(url.contains("maxTotalChargeUsd=0.01"));
                    var input=(Map<?,?>)body;
                    assertEquals(List.of(source),input.get("postUrls")); assertEquals(true,input.get("downloadVideos"));
                    assertEquals("none",input.get("transcriptMode"));
                    assertFalse(input.containsKey("downloadAudio")); assertFalse(input.containsKey("downloadCovers"));
                    return json.valueToTree(Map.of("data",Map.of("id","run-fixture-1","status","SUCCEEDED",
                            "defaultDatasetId","dataset-fixture-1","usageTotalUsd",0.000002,
                            "pricingInfo",Map.of("pricingModel","PAY_PER_EVENT"))));
                }
                if (url.contains("/records/OUTPUT"))
                    return json.valueToTree(Map.of("billingStatus","confirmed","chargedTotalUsd",0.000002));
                return json.valueToTree(List.of(Map.of("inputIndex",0,"submittedVideoUrl",source,"id",id,
                        "status","success","type","video","video",Map.of("durationMs",12000,
                                "file",Map.of("recordKey","video-fixture.mp4","storageId","storagefixture123",
                                        "downloadUrl","https://api.apify.com/v2/key-value-stores/storagefixture123/records/video-fixture.mp4",
                                        "bytes",fixture.length,"mimeType","video/mp4","sha256",hash)))));
            }
        };
        var reads=new AtomicInteger();
        var provider=new ApifyTikTokFileProvider(db,api,(store,key,max)->{
            reads.incrementAndGet(); assertEquals("storagefixture123",store); assertEquals("video-fixture.mp4",key);
            assertEquals(fixture.length,max); return new ApifyTikTokFileProvider.Downloaded(fixture,"video/mp4");
        },"fixture-token",10_000);
        var selected=new VideoProvider.Clip(id,source+" | ScrapingMonkey author=@creator",12,null,null,null,null,null,true);
        var verified=new VerifiedVideo(temp.resolve("media").toString(),true,true,false,(url,path)->fail(),
                (bytes,seconds)->seconds==12 && java.util.Arrays.equals(bytes,fixture));
        var acquired=provider.acquire(selected,42,verified);
        assertEquals(hash,acquired.hash()); assertEquals(fixture.length,acquired.bytes()); assertEquals(12,acquired.seconds());
        assertTrue(java.nio.file.Files.isRegularFile(temp.resolve("media").resolve(hash+".mp4")));
        assertEquals(1,reads.get()); assertEquals(3,calls.size());
        assertEquals(2,db.queryForObject("SELECT actual FROM api_usage WHERE provider='apify-tiktok-file'",Integer.class));
    }

    @Test void refusesUnknownPermissionPhotoAndExistingDirect403CandidateWithoutCallingActor() throws Exception {
        var api=new MetadataHttp() { @Override JsonNode request(String u,String h,String c,Object b) { fail("Actor must not run"); return null; } };
        var provider=new ApifyTikTokFileProvider(db,api,(s,k,m)->fail("KV must not be read"),"fixture-token",10_000);
        var verified=new VerifiedVideo(temp.resolve("media").toString(),true,true,false,(u,p)->fail(),(b,s)->true);
        var denied=new VideoProvider.Clip("7412345678901234567","https://www.tiktok.com/@creator/video/7412345678901234567",12,
                null,null,null,null,null,false);
        assertThrows(java.io.IOException.class,()->provider.acquire(denied,42,verified));
        var direct403=new VideoProvider.Clip("7412345678901234567","https://www.tiktok.com/@creator/video/7412345678901234567 | ScrapingMonkey author=@creator",
                12,null,null,null,null,"https://v16-webapp.tiktok.com/file.mp4",true);
        assertThrows(java.io.IOException.class,()->provider.acquire(direct403,42,verified));
        var rejectedDirect=new VideoProvider.Clip("7412345678901234567","https://www.tiktok.com/@creator/video/7412345678901234567 | ScrapingMonkey author=@creator",
                12,null,null,null,null,"https://unexpected.example/file.mp4",true);
        assertThrows(java.io.IOException.class,()->provider.acquire(rejectedDirect,42,verified));
        var photo=new VideoProvider.Clip("7412345678901234567","https://www.tiktok.com/@creator/photo/7412345678901234567 | ScrapingMonkey author=@creator",
                12,null,null,null,null,null,true);
        assertThrows(java.io.IOException.class,()->provider.acquire(photo,42,verified));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM api_usage WHERE provider='apify-tiktok-file'",Integer.class));
    }

    @Test void rejectsMetadataMismatchBeforeKvRead() throws Exception {
        String id="7412345678901234567", source="https://www.tiktok.com/@creator/video/"+id;
        MetadataHttp api=new MetadataHttp() {
            @Override JsonNode request(String url,String header,String credential,Object body) {
                if (body!=null) return json.valueToTree(Map.of("data",Map.of("id","run-fixture-2","status","SUCCEEDED",
                        "defaultDatasetId","dataset-fixture-2","usageTotalUsd",0.000002,
                        "pricingInfo",Map.of("pricingModel","PAY_PER_EVENT"))));
                if (url.contains("/records/OUTPUT"))
                    return json.valueToTree(Map.of("billingStatus","confirmed","chargedTotalUsd",0.000002));
                return json.valueToTree(List.of(Map.of("inputIndex",0,"submittedVideoUrl",source,"id","bad-id",
                        "status","success","type","photo","video",Map.of())));
            }
        };
        var provider=new ApifyTikTokFileProvider(db,api,(s,k,m)->fail("KV must not be read"),"fixture-token",10_000);
        var selected=new VideoProvider.Clip(id,source+" | ScrapingMonkey author=@creator",12,null,null,null,null,null,true);
        var verified=new VerifiedVideo(temp.resolve("media").toString(),true,true,false,(u,p)->fail(),(b,s)->true);
        assertThrows(java.io.IOException.class,()->provider.acquire(selected,43,verified));
    }
}

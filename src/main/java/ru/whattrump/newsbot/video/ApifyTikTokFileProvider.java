package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.ops.BudgetLedger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Downloads a selected, already permission-checked public TikTok video through the Actor's KV record. */
@Component
final class ApifyTikTokFileProvider {
    static final long RUN_CAP_MICRO_USD = 10_000;
    private static final String PROVIDER = "apify-tiktok-file";
    private static final String API = "https://api.apify.com/v2/";

    record Downloaded(byte[] bytes,String mimeType) {}
    @FunctionalInterface interface KvReader { Downloaded read(String storageId,String recordKey,long maxBytes) throws IOException; }

    private final MetadataHttp http;
    private final KvReader kv;
    private final BudgetLedger ledger;
    private final String token;
    private final long limit;

    @Autowired
    ApifyTikTokFileProvider(JdbcTemplate db,@Value("${APIFY_TOKEN:}") String token,
                            @Value("${app.v2.apify-tiktok-file-limit-microusd:0}") long limit) {
        this(db,new MetadataHttp(),(store,key,max)->readKvRecord(store,key,max,token),token,limit);
    }

    ApifyTikTokFileProvider(JdbcTemplate db,MetadataHttp http,KvReader kv,String token,long limit) {
        this.http=http; this.kv=kv; this.token=token; this.limit=limit;
        this.ledger=new BudgetLedger(db,Clock.systemUTC(),PROVIDER,limit,limit);
    }

    VerifiedVideo.Acquired acquire(VideoProvider.Clip selected,long newsId,VerifiedVideo verified) throws IOException {
        if (selected==null || !selected.downloadEnabled() || !ApprovedTikTok.sourceMatchesClip(selected)
                || selected.caption()==null || !selected.caption().contains("ScrapingMonkey author=@"))
            throw new IOException("TikTok candidate lacks verified public download permission");
        // A direct URL that returned 403 must never be retried through another provider.
        if (selected.downloadUrl()!=null && !selected.downloadUrl().isBlank())
            throw new IOException("A direct download URL exists or was rejected; provider fallback is not applicable");
        if (token==null || token.isBlank() || limit<RUN_CAP_MICRO_USD)
            throw new IOException("Apify TikTok file provider is disabled or has no budget reserve");

        String source=selected.caption().split(" ",2)[0];
        String operation="video/"+newsId+"/"+selected.id();
        if (!ledger.reserve(operation,RUN_CAP_MICRO_USD)) throw new IOException("Apify TikTok file budget reserve unavailable");
        JsonNode run=request("acts/apple_yang~tiktok-video-scraper/runs?maxTotalChargeUsd=0.01&timeout=45&waitForFinish=8",
                Map.of("postUrls",List.of(source),"downloadVideos",true,"transcriptMode","none","videoQuality","compatible"));
        String runId=identifier(run.path("data"),"id");
        for (int i=0;i<5 && List.of("READY","RUNNING","TIMING-OUT","ABORTING").contains(run.path("data").path("status").asText());i++)
            run=request("actor-runs/"+runId+"?waitForFinish=8",null);
        JsonNode result=run.path("data");
        if (!runId.equals(identifier(result,"id")) || !"SUCCEEDED".equals(result.path("status").asText())
                || !"PAY_PER_EVENT".equals(result.path("pricingInfo").path("pricingModel").asText())
                || !result.path("usageTotalUsd").isNumber()) throw new IOException("Apify TikTok file run did not complete with verifiable cost");
        JsonNode output=request("actor-runs/"+runId+"/key-value-store/records/OUTPUT",null);
        if (!"confirmed".equals(output.path("billingStatus").asText()) || !output.path("chargedTotalUsd").isNumber())
            throw new IOException("Apify final confirmed billing is not available; budget reserve remains held");
        long cost=output.path("chargedTotalUsd").decimalValue().movePointRight(6)
                .setScale(0,java.math.RoundingMode.CEILING).longValueExact();
        ledger.settle(operation,cost);
        if (cost>RUN_CAP_MICRO_USD) throw new IOException("Apify TikTok file run exceeded its cost cap");
        String dataset=identifier(result,"defaultDatasetId");
        JsonNode rows=request("datasets/"+dataset+"/items?clean=true&format=json",null);
        if (!rows.isArray() || rows.size()!=1) throw new IOException("Apify TikTok file run returned no unique video row");
        JsonNode row=rows.get(0);
        if (!"success".equals(row.path("status").asText()) || !"video".equals(row.path("type").asText())
                || !selected.id().equals(row.path("id").asText()) || !source.equals(row.path("submittedVideoUrl").asText()))
            throw new IOException("Apify TikTok result identity or media status mismatch");
        JsonNode file=row.path("video").path("file");
        String store=field(file,"storageId"), key=field(file,"recordKey"), hash=field(file,"sha256"), mime=field(file,"mimeType");
        long bytes=file.path("bytes").asLong(-1), durationMs=row.path("video").path("durationMs").asLong(-1);
        if (!hash.matches("[a-f0-9]{64}") || bytes<1 || bytes>45L*1024*1024 || durationMs<3000
                || durationMs>VideoProvider.MAX_DURATION_SECONDS*1000L)
            throw new IOException("Apify TikTok file metadata failed size, hash or duration checks");
        Downloaded downloaded=kv.read(store,key,bytes);
        if (downloaded.bytes().length!=bytes || !mime.equalsIgnoreCase(downloaded.mimeType()))
            throw new IOException("Apify KV file size or MIME type mismatch");
        var clip=new VideoProvider.Clip(selected.id(),selected.caption(),(int)Math.ceil(durationMs/1000.0),selected.views(),
                selected.hash(),selected.lastUse(),selected.rightsUntil(),null,true);
        return verified.acquireApifyTikTok(clip,downloaded.bytes(),downloaded.mimeType(),hash,bytes,clip.seconds());
    }

    private JsonNode request(String path,Object body) throws IOException {
        try { return http.request(API+path,"Authorization","Bearer "+token,body); }
        catch (RuntimeException failure) { throw new IOException("Apify TikTok file API request failed",failure); }
    }

    private static String identifier(JsonNode node,String key) throws IOException {
        String value=node.path(key).asText("");
        if (!value.matches("[A-Za-z0-9_-]{1,100}")) throw new IOException("Invalid Apify run/storage identifier");
        return value;
    }

    private static String field(JsonNode node,String key) throws IOException {
        String value=node.path(key).asText("");
        if (value.isBlank()) throw new IOException("Apify file metadata is incomplete");
        return value;
    }

    private static Downloaded readKvRecord(String storageId,String recordKey,long maxBytes,String token) throws IOException {
        if (!storageId.matches("[A-Za-z0-9_-]{1,100}") || !safeRecordKey(recordKey))
            throw new IOException("Invalid Apify KV record identity");
        HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        URI endpoint=URI.create(API+"key-value-stores/"+storageId+"/records/"+recordKey);
        HttpResponse<java.io.InputStream> response=send(client,HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(35)).header("Authorization","Bearer "+token)
                .GET().build());
        if (response.statusCode()==302) {
            response.body().close();
            String location=response.headers().firstValue("Location").orElseThrow(()->new IOException("Apify KV redirect lacks location"));
            URI redirect=endpoint.resolve(location);
            String host=redirect.getHost();
            if (!"https".equalsIgnoreCase(redirect.getScheme()) || host==null || redirect.getUserInfo()!=null
                    || !(host.equals("api.apify.com") || host.equals("apifyusercontent.com") || host.endsWith(".apifyusercontent.com")))
                throw new IOException("Apify KV redirect host is not approved");
            response=send(client,HttpRequest.newBuilder(redirect).timeout(Duration.ofSeconds(35)).GET().build());
        }
        if (response.statusCode()!=200) { response.body().close(); throw new IOException("Apify KV record returned HTTP "+response.statusCode()); }
        String mime=response.headers().firstValue("Content-Type").orElse("").split(";",2)[0].strip();
        long declared=response.headers().firstValueAsLong("Content-Length").orElse(-1);
        if (!"video/mp4".equalsIgnoreCase(mime) || declared>maxBytes) { response.body().close(); throw new IOException("Apify KV response MIME or size is invalid"); }
        try (var input=response.body()) { return new Downloaded(input.readNBytes((int)maxBytes+1),mime); }
    }

    private static boolean safeRecordKey(String value) {
        if (value==null || value.length()>250 || !value.matches("[A-Za-z0-9._/-]+")
                || value.startsWith("/") || value.endsWith("/") || value.contains("//")) return false;
        for (String part:value.split("/")) if (part.isBlank() || part.equals(".") || part.equals("..")) return false;
        return true;
    }

    private static HttpResponse<java.io.InputStream> send(HttpClient client,HttpRequest request) throws IOException {
        try { return client.send(request,HttpResponse.BodyHandlers.ofInputStream()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Apify KV download interrupted",interrupted); }
    }
}

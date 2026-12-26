package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.ops.BudgetLedger;
import ru.whattrump.newsbot.util.HashUtil;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Enriches one already selected Steadyfetch candidate; it never searches TikTok. */
@Component
final class ScrapingMonkeyTikTokMetadata {
    static final long RUN_CAP_MICRO_USD = 10_000;
    private static final String PROVIDER = "apify-scrapingmonkey";
    private static final String API = "https://api.apify.com/v2/";
    private final MetadataHttp http;
    private final BudgetLedger ledger;
    private final String token;
    private final long limit;

    @Autowired
    ScrapingMonkeyTikTokMetadata(JdbcTemplate db,
            @Value("${APIFY_TOKEN:}") String token,
            @Value("${app.v2.scrapingmonkey-limit-microusd:0}") long limit) {
        this(db, new MetadataHttp(), token, limit);
    }

    ScrapingMonkeyTikTokMetadata(JdbcTemplate db, MetadataHttp http, String token, long limit) {
        this.http = http;
        this.token = token;
        this.limit = limit;
        this.ledger = new BudgetLedger(db, Clock.systemUTC(), PROVIDER, limit, limit);
    }

    VideoProvider.Clip enrich(VideoProvider.Clip selected, long newsId) {
        if (selected == null || !ApprovedTikTok.sourceMatchesClip(selected))
            throw new IllegalArgumentException("ScrapingMonkey requires the selected canonical TikTok video URL");
        if (token == null || token.isBlank() || limit < RUN_CAP_MICRO_USD)
            throw new IllegalStateException("ScrapingMonkey metadata is disabled or has no approved budget reserve");

        String sourceUrl = selected.caption().split(" ", 2)[0];
        String operation = "video/" + newsId + "/" + HashUtil.sha256(selected.id());
        if (!ledger.reserve(operation, RUN_CAP_MICRO_USD))
            throw new IllegalStateException("ScrapingMonkey budget reserve unavailable");

        JsonNode run = request("acts/scrapingmonkey~tiktok-scraper/runs?maxTotalChargeUsd=0.01&timeout=45&waitForFinish=8",
                Map.of("mode", "video", "startUrls", List.of(Map.of("url", sourceUrl)), "maxResults", 1));
        String runId = identifier(run.path("data"), "id");
        for (int i = 0; i < 5 && List.of("READY", "RUNNING", "TIMING-OUT", "ABORTING")
                .contains(run.path("data").path("status").asText()); i++)
            run = request("actor-runs/" + runId + "?waitForFinish=8", null);
        JsonNode result = run.path("data");
        if (!runId.equals(identifier(result, "id")) || !"SUCCEEDED".equals(result.path("status").asText())
                || !"PAY_PER_EVENT".equals(result.path("pricingInfo").path("pricingModel").asText())
                || !result.path("usageTotalUsd").isNumber())
            throw new IllegalStateException("ScrapingMonkey run did not return a verifiable completed cost");
        long cost = result.get("usageTotalUsd").decimalValue().movePointRight(6)
                .setScale(0, java.math.RoundingMode.CEILING).longValueExact();
        ledger.settle(operation, cost);
        if (cost > RUN_CAP_MICRO_USD) throw new IllegalStateException("ScrapingMonkey run exceeded the per-run cost cap");

        String dataset = identifier(result, "defaultDatasetId");
        JsonNode rows = request("datasets/" + dataset + "/items?view=overview&clean=true&format=json", null);
        if (!rows.isArray() || rows.size() != 1)
            throw new IllegalStateException("ScrapingMonkey did not return exactly one video detail row");
        return merge(selected, rows.get(0));
    }

    private JsonNode request(String path, Object body) {
        return http.request(API + path, "Authorization", "Bearer " + token, body);
    }

    private static String identifier(JsonNode data, String field) {
        String id = data.path(field).asText("");
        if (!id.matches("[A-Za-z0-9_-]{1,100}")) throw new IllegalStateException("Invalid ScrapingMonkey run result");
        return id;
    }

    static VideoProvider.Clip merge(VideoProvider.Clip selected, JsonNode row) {
        if (!"video".equals(row.path("resultType").asText())
                || !"video".equals(row.path("mediaType").asText())
                || !selected.id().equals(row.path("id").asText())
                || !row.path("url").asText().equals(selected.caption().split(" ", 2)[0])
                || !row.path("isPrivate").isBoolean() || row.path("isPrivate").booleanValue()
                || !row.path("isSecret").isBoolean() || row.path("isSecret").booleanValue()
                || !"public".equals(row.path("availability").asText())
                || !row.path("downloadEnabled").isBoolean()
                || !row.path("downloadEnabled").booleanValue())
            throw new IllegalStateException("ScrapingMonkey identity, public status or download permission did not match");

        String author = row.path("username").asText("");
        String downloadUrl = row.path("downloadUrl").asText("");
        if (!author.matches("[A-Za-z0-9_.]{1,32}")
                || (!downloadUrl.isBlank() && !ApprovedTikTok.directUrl(downloadUrl)))
            throw new IllegalStateException("ScrapingMonkey returned invalid author or direct download URL");
        double duration = row.path("durationSeconds").asDouble(-1);
        if (!Double.isFinite(duration) || duration < 3 || duration > VideoProvider.MAX_DURATION_SECONDS)
            throw new IllegalStateException("ScrapingMonkey returned invalid video duration");
        int seconds = (int) Math.ceil(duration);
        Long views = selected.views();
        if (row.path("viewsCount").canConvertToLong() && row.path("viewsCount").asLong(-1) >= 0)
            views = Long.valueOf(row.path("viewsCount").asLong());
        String caption = selected.caption() + " | ScrapingMonkey author=@" + author;
        return new VideoProvider.Clip(selected.id(), caption, seconds, views, selected.hash(), selected.lastUse(),
                selected.rightsUntil(), downloadUrl.isBlank()?null:downloadUrl, true);
    }
}

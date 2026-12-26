package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.whattrump.newsbot.ops.BudgetLedger;
import ru.whattrump.newsbot.util.HashUtil;
import java.time.Clock;
import java.util.*;

public final class TikTokVideoProvider implements VideoProvider {
    private static final String API="https://api.apify.com/v2/";
    private static final String PROVIDER="apify-steadyfetch";
    private static final long RUN_CAP=150_000;
    private final JdbcTemplate db;
    private final MetadataHttp http;
    private final BudgetLedger ledger;
    private final String token;
    private final long news;
    private final long limit;
    private final long runCap;

    TikTokVideoProvider(JdbcTemplate db,MetadataHttp http,String token,long news,long limit) {
        this.db=db;
        this.http=http;
        this.token=token;
        this.news=news;
        this.limit=limit;
        this.runCap=Math.min(RUN_CAP,limit);
        this.ledger=new BudgetLedger(db,Clock.systemUTC(),PROVIDER,limit,limit);
    }

    TikTokVideoProvider(JdbcTemplate db, MetadataHttp http, String token, long news,
                        long daily, long monthly) {
        this.db=db;
        this.http=http;
        this.token=token;
        this.news=news;
        this.limit=0;
        this.runCap=Math.min(RUN_CAP,Math.min(daily,monthly));
        this.ledger=new BudgetLedger(db,Clock.systemUTC(),PROVIDER,daily,monthly);
    }

    public Source source() { return Source.TIKTOK; }

    private JsonNode call(String path,Object input) {
        return http.request(API+path,"Authorization","Bearer "+token,input);
    }

    private static String identifier(JsonNode data,String field) {
        String id=data.path(field).asText("");
        if (!id.matches("[A-Za-z0-9_-]{1,80}")) throw new IllegalStateException("Нет идентификатора");
        return id;
    }

    public List<Clip> search(String phrase) {
        return search(List.of(phrase), false);
    }

    List<Clip> searchBatch(List<String> phrases) {
        return search(phrases, true);
    }

    private List<Clip> search(List<String> phrases, boolean autonomous) {
        if (token==null || token.isBlank() || phrases.isEmpty() || phrases.size()>4 ||
                phrases.stream().anyMatch(phrase->phrase.isBlank() || phrase.length()>100 || phrase.contains("://")))
            throw new IllegalStateException("Поиск недоступен");
        String operation="tt/"+news+"/"+(autonomous ? "autonomous" : HashUtil.sha256(phrases.getFirst()));
        var transaction=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                        Objects.requireNonNull(db.getDataSource())));
        String runSetting="apify.run."+operation;
        String existingId=db.query("SELECT value FROM settings WHERE name=?",
                (rs,row)->rs.getString(1),runSetting).stream().findFirst().orElse(null);
        transaction.executeWithoutResult(status -> {
            boolean hasOperation=db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM api_usage WHERE provider=? AND operation=?)
                    """,Boolean.class,PROVIDER,operation);
            if (!hasOperation && !ledger.reserve(operation,runCap))
                throw new IllegalStateException("Нет резерва");
            if (existingId!=null && !hasOperation)
                throw new IllegalStateException("Запуск без записи расхода");
            if (existingId==null && hasOperation)
                throw new IllegalStateException("Нет ID уже оплаченного запуска");
            boolean hasPending=db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM api_usage WHERE provider=? AND operation=? AND actual IS NULL)
                    """,Boolean.class,PROVIDER,operation);
            if (hasOperation && !hasPending && !autonomous)
                throw new IllegalStateException("Поиск уже оплачен");
            int pendingCount=db.queryForObject("SELECT count(*) FROM api_usage WHERE provider=? AND actual IS NULL",
                    Integer.class,PROVIDER);
            if (pendingCount!=(hasPending?1:0))
                throw new IllegalStateException("Сверьте бюджет Steadyfetch");
            if (autonomous) return;
            long total=db.queryForObject("""
                    SELECT sum(coalesce(actual,reserved)) FROM api_usage WHERE provider=?
                    """,Long.class,PROVIDER);
            if (total>limit) throw new IllegalStateException("Сверьте бюджет пилота");
        });
        try {
            JsonNode run;
            String id;
            if (existingId!=null) {
                id=existingId;
                run=call("actor-runs/"+id+"?waitForFinish=8",null).path("data");
            } else {
                String chargeCap=java.math.BigDecimal.valueOf(runCap,6).stripTrailingZeros().toPlainString();
                run=call("acts/steadyfetch~tiktok-keyword-search/runs?maxTotalChargeUsd="+chargeCap+"&timeout=45&waitForFinish=8",
                        Map.of("keywords",phrases,"maxResults",10,"maxEmptyPages",1,"transcripts",false)).path("data");
                id=identifier(run,"id");
                db.update("INSERT INTO settings(name,value,updated_at) VALUES(?,?,?)",
                        runSetting,id,java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).toString());
            }
            for (int i=0;i<20 && Set.of("READY","RUNNING","TIMING-OUT","ABORTING").contains(run.path("status").asText());i++)
                run=call("actor-runs/"+id+"?waitForFinish=8",null).path("data");
            if (!id.equals(identifier(run,"id")) || !"SUCCEEDED".equals(run.path("status").asText())
                    || !"PAY_PER_EVENT".equals(run.path("pricingInfo").path("pricingModel").asText())
                    || !run.path("usageTotalUsd").isNumber()) throw new IllegalStateException();
            long cost=run.get("usageTotalUsd").decimalValue().movePointRight(6)
                    .setScale(0,java.math.RoundingMode.CEILING).longValueExact();
            if (cost<0) throw new IllegalStateException();
            ledger.settle(operation,cost);
            if (cost>runCap) throw new IllegalStateException();
            var items=call("datasets/"+identifier(run,"defaultDatasetId")+"/items?clean=true&limit=10",null);
            if (!items.isArray()) throw new IllegalStateException();
            var clips=new ArrayList<Clip>();
            for (var item:items) {
                if (clips.size()==10) break;
                parse(item).ifPresent(clips::add);
            }
            return List.copyOf(clips);
        } catch (MetadataHttp.HttpFailure failure) {
            throw new IllegalStateException("TikTok request failed: HTTP "+failure.status()+" "+
                    failure.errorType()+": "+failure.safeMessage());
        } catch (RuntimeException failure) {
            throw new IllegalStateException("TikTok недоступен, проверьте реестр запусков");
        }
    }

    static Optional<Clip> parse(JsonNode row) {
        String id=row.path("videoId").asText("");
        String author=row.path("authorHandle").asText("").replaceFirst("^@","");
        String url=row.path("videoUrl").asText("");
        if (author.isEmpty() && url.matches("https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/[0-9]{5,24}"))
            author=url.substring(url.indexOf('@')+1,url.indexOf("/video/"));
        if (!id.matches("[0-9]{5,24}") || !author.matches("[A-Za-z0-9_.]{1,32}")
                || !url.equals("https://www.tiktok.com/@"+author+"/video/"+id)
                ) return Optional.empty();
        double duration=row.path("durationSeconds").asDouble(-1);
        if (!Double.isFinite(duration) || duration<3 || duration>VideoProvider.MAX_DURATION_SECONDS) return Optional.empty();
        int seconds=(int)Math.ceil(duration);
        var caption=new StringJoiner(" | ");
        caption.add(url);
        for (String field:List.of("caption","hashtags","musicTitle","musicAuthor","musicOriginal",
                "createTime","likes","shares","query")) {
            var value=row.path(field);
            if (!value.isMissingNode() && !value.isNull() && (value.isValueNode() || value.isArray()))
                caption.add(field+"="+value);
        }
        var plays=row.path("plays");
        Long views=plays.isIntegralNumber() && plays.canConvertToLong() && plays.longValue()>=0 ? plays.longValue() : null;
        String downloadUrl=row.path("downloadUrl").asText("");
        if (downloadUrl.isBlank()) downloadUrl=null;
        return Optional.of(new Clip(id,caption.toString(),seconds,views,null,null,null,
                downloadUrl,row.path("downloadEnabled").isBoolean() && row.path("downloadEnabled").booleanValue()));
    }
}

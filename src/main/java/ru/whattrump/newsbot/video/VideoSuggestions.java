package ru.whattrump.newsbot.video;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.ranking.Policies;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

@Service
public class VideoSuggestions {
    public record Suggestion(String version,int position,String source,String asset,String caption,int score,String url,boolean attachable) {}
    private final JdbcTemplate db;
    private final RuntimeSettings settings;
    private final VideoFinder finder;
    private ScrapingMonkeyTikTokMetadata scrapingMonkey;
    private ApifyTikTokFileProvider apifyTikTokFileProvider;
    private final MetadataHttp http=new MetadataHttp();
    @Value("${app.v2.tiktok-enabled:false}") private boolean tikTok;
    @Value("${app.v2.apify-limit-microusd:0}") private long limit;
    @Value("${app.v2.scrapingmonkey-enabled:false}") private boolean scrapingMonkeyEnabled;
    @Value("${app.v2.scrapingmonkey-limit-microusd:0}") private long scrapingMonkeyLimit;
    @Value("${app.v2.apify-tiktok-files:false}") private boolean apifyTikTokFilesEnabled;
    @Value("${app.v2.apify-tiktok-file-limit-microusd:0}") private long apifyTikTokFileLimit;
    @org.springframework.beans.factory.annotation.Autowired private VerifiedVideo verified;
    private final boolean allowYouTube;
    private final VideoSelection selection;
    private final Clock clock;
    @Value("${app.pilot.tiktok-replay:}") private String replay;
    @Value("${app.v2.tiktok-index-enabled:false}") private boolean tikTokIndex;
    @Value("${app.v2.tiktok-index-python:python3}") private String tikTokPython;
    @Value("${app.v2.tiktok-index-script:scripts/tiktok-index.py}") private String tikTokScript;
    @Value("${app.v2.tiktok-index-steadyfetch:false}") private boolean steadyfetch;
    @Value("${app.v2.searxng-url:}") private String searxngUrl = "";
    @Value("${app.pilot.searxng-url:}") private String pilotSearxngUrl = "";
    @Value("${app.pilot.searxng-engine:duckduckgo}") private String pilotSearxngEngine = "duckduckgo";

    private String searxngUrl() { return settings.pilot() ? pilotSearxngUrl : searxngUrl; }
    private String searxngEngine() { return settings.pilot() ? pilotSearxngEngine : "bing videos"; }
    private boolean searxngConfigured() { return !searxngUrl().isBlank(); }
    private TikTokIndexProvider index() { return new TikTokIndexProvider(tikTokPython,tikTokScript); }
    @Value("${app.v2.steadyfetch-daily-microusd:0}") private long steadyfetchDaily;
    @Value("${app.v2.steadyfetch-monthly-microusd:0}") private long steadyfetchMonthly;
    @Value("${app.v2.tiktok-download:false}") private boolean indexedDownload;
    @Value("${app.v2.tiktok-editor-preview:false}") private boolean indexedPreview;

    public boolean autonomousTikTokActive() {
        if (!tikTokIndex || !indexedDownload || !indexedPreview || verified==null || semantic==null) return false;
        if (searxngConfigured()) {
            return !steadyfetch && (settings.pilot() ? settings.validPilot() : "admin".equals(settings.publishMode()));
        }
        return steadyfetch && steadyfetchDaily>=150_000 && steadyfetchMonthly>=150_000
                && (settings.pilot() ? settings.validPilot() : "admin".equals(settings.publishMode()));
    }

    public boolean bingVideoSearchActive() {
        return searxngConfigured() && "bing videos".equals(searxngEngine()) && autonomousTikTokActive();
    }

    private boolean indexActive() {
        return steadyfetch || searxngConfigured() ? autonomousTikTokActive() : tikTokIndex && settings.validPilot() && semantic!=null;
    }
    private BatchVideoRanker semantic;
    private ru.whattrump.newsbot.ops.BudgetLedger semanticBudget;

    @org.springframework.beans.factory.annotation.Autowired
    void configureSemantic(BatchVideoRanker ranker,
            @Value("${app.v2.video-semantic:false}") boolean enabled,
            @Value("${app.v2.video-daily-microusd:0}") long daily,
            @Value("${app.v2.video-monthly-microusd:0}") long monthly) {
        if (enabled && daily>0 && monthly>0) {
            semantic=ranker;
            semanticBudget=new ru.whattrump.newsbot.ops.BudgetLedger(db,clock,"deepseek-video",daily,monthly);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void configureScrapingMonkey(ScrapingMonkeyTikTokMetadata metadata) { this.scrapingMonkey=metadata; }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void configureApifyTikTokFileProvider(ApifyTikTokFileProvider provider) { this.apifyTikTokFileProvider=provider; }

    public VideoSuggestions(JdbcTemplate db,RuntimeSettings settings,VideoFinder finder,
                            @Value("${app.v2.youtube-metadata:false}") boolean allowYouTube) {
        this.db=db;
        this.settings=settings;
        this.finder=finder;

        this.allowYouTube=allowYouTube;
        this.clock=Clock.systemUTC();
        this.selection=new VideoSelection(clock);
    }

    public void prepare(long news,AssociationV41 assessment,String headline) {
        boolean autonomous=autonomousTikTokActive();
        List<String> queries=autonomous ? assessment.tikTokQueries(headline) : assessment.russianQueries(headline);
        if (queries.isEmpty() && !autonomous) queries=assessment.queries(headline).stream().limit(3).toList();
        var providers=new ArrayList<VideoProvider>();
        providers.add(new MediaLibrary(db,clock));
        var external=new ArrayList<VideoProvider>();
        if (!searxngConfigured() && replay!=null && !replay.isBlank()) {
            if (!settings.validPilot()) throw new IllegalStateException("Запись поиска разрешена только в пилоте");
            external.add(new VideoProvider() {
                public Source source() { return Source.TIKTOK; }
                public List<Clip> search(String phrase) {
                    var path=java.nio.file.Path.of(replay);
                    try {
                        if (java.nio.file.Files.size(path)>2_000_000) throw new IllegalStateException();
                        var items=new com.fasterxml.jackson.databind.ObjectMapper().readTree(path.toFile()).path("items");
                        if (!items.isArray()) throw new IllegalStateException();
                        var clips=new ArrayList<Clip>();
                        for (var item:items) TikTokVideoProvider.parse(item).ifPresent(clips::add);
                        return clips.stream().limit(10).toList();
                    } catch (java.io.IOException error) {
                        throw new IllegalStateException("Не удалось прочитать запись поиска");
                    }
                }
            });
        } else if (!searxngConfigured() && !steadyfetch && !indexActive() && tikTok && limit>=50_000 && limit<=100000)
            external.add(new TikTokVideoProvider(db,http,System.getenv("APIFY_TOKEN"),news,limit));
        if (!searxngConfigured() && allowYouTube) external.addFirst(new YouTubeDataProvider(http,System.getenv("YOUTUBE_API_KEY")));
        if ("tiktok".equals(settings.get("video.first"))) Collections.reverse(external);
        if (replay!=null && !replay.isBlank()) providers.addAll(0,external);
        else if (!external.isEmpty() && external.getFirst().source()==VideoProvider.Source.YOUTUBE) {
            providers.addFirst(external.removeFirst());
            providers.addAll(external);
        } else providers.addAll(external);
        if (indexActive()) providers.addFirst(index());
        var mechanisms=new HashMap<String,String>();
        for (var idea:assessment.ideas()) {
            for (var language:List.of(idea.en(),idea.ru())) {
                for (String phrase:language) mechanisms.put(phrase.strip().toLowerCase(Locale.ROOT),idea.mechanism());
            }
        }
        save(news,queries,providers,policy(),mechanisms,headline);
    }

    private Policies.Policy policy() {
        var base = "video-v2".equals(settings.get("ranker.video.policy")) ? Policies.VIDEO2 : Policies.VIDEO1;
        int threshold=ru.whattrump.newsbot.ranking.NewsAssessment.threshold(settings,"ranker.video.threshold",base.threshold());
        return new Policies.Policy(base.id(),base.weights(),threshold);
    }

    private String policyKey(Policies.Policy policy) { return policy.id()+"/"+policy.threshold(); }

    void save(long news,List<String> queries,List<VideoProvider> providers,Policies.Policy policy) {
        save(news,queries,providers,policy,Map.of(),String.join(" ",queries));
    }

    private void save(long news,List<String> queries,List<VideoProvider> providers,Policies.Policy policy,
                      Map<String,String> mechanisms,String headline) {
        var provenance=new HashMap<String,String>();
        var shown=new ArrayList<VideoSelection.Pick>();
        int remaining=12;
        var seen=new HashSet<String>();
        var hashes=new HashSet<String>();
        for (var provider:providers) {
            if (remaining==0) break;
            if (provider instanceof TikTokIndexProvider indexed) {
                if (prepareIndexed(news,queries,policy,provenance,shown,seen,indexed)) break;
                continue;
            }
            if (provider.source()==VideoProvider.Source.YOUTUBE) {
                try {
                    var all=new LinkedHashMap<String,List<VideoSelection.Metadata>>();
                    for (String query:queries.stream().distinct().limit(5).toList()) {
                        try {
                            all.put(query,provider.search(query).stream()
                                    .map(clip->new VideoSelection.Metadata(provider.source(),clip)).toList());
                        } catch (IllegalStateException unavailable) {
                            org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                                    .warn("Поиск YouTube для новости #{} недоступен",news);
                            break;
                        }
                    }
                    var rows=new ArrayList<VideoSelection.Metadata>();
                    for (var entry:YouTubeShortlist.select(all,headline)) {
                        var row=authorize(entry.row());
                        if (row==null || !seen.add(row.key())
                                || (row.clip().hash()!=null && !hashes.add(row.clip().hash()))) continue;
                        provenance.put(row.key(),entry.query());
                        rows.add(row);
                    }
                    for (var pick:rank(news,queries,policy,rows)) {
                        var resolved=materialize(pick,news);
                        if (resolved!=null) shown.add(resolved);
                        if (shown.stream().anyMatch(this::ready)) break;
                    }
                    if (shown.stream().anyMatch(this::ready)) break;
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class).warn("Пакет YouTube #{}: {}",news,
                            ru.whattrump.newsbot.llm.StructuredOutput.diagnostic(unavailable));
                }
                continue;
            }
            if (provider instanceof MediaLibrary library && semantic!=null) {
                var rows=new ArrayList<VideoSelection.Metadata>();
                for (var clip:library.fallback(queries)) {
                    var row=authorize(new VideoSelection.Metadata(provider.source(),clip));
                    if (row==null || !seen.add(row.key()) || !hashes.add(clip.hash())) continue;
                    rows.add(row);
                    provenance.put(row.key(),"разрешённая медиатека");
                }
                try {
                    shown.addAll(rank(news,queries,policy,rows));
                    if (shown.stream().anyMatch(this::ready)) break;
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class).warn("Пакет медиатеки #{}: {}",news,
                            ru.whattrump.newsbot.llm.StructuredOutput.diagnostic(unavailable));
                }
                continue;
            }
            int capacity=remaining;
            if (provider.source()==VideoProvider.Source.LIBRARY && providers.size()>1) capacity=Math.min(4,remaining);
            else if (provider!=providers.getLast()) capacity=Math.min(6,remaining);
            int attempts=provider.source()==VideoProvider.Source.YOUTUBE?2:3;
            int left=capacity;
            int attemptsLeft=Math.min(attempts,queries.size());
            for (String phrase:queries.stream().distinct().limit(attempts).toList()) {
                if (left==0) break;
                var limits=new VideoSelection.Limits(1,1,1,Math.ceilDiv(left,Math.max(1,attemptsLeft--)),3,30);
                var rows=selection.collect(List.of(provider),List.of(phrase),limits).stream()
                        .filter(row->seen.add(row.key())).map(this::authorize).filter(Objects::nonNull)
                        .filter(row->row.clip().hash()==null || hashes.add(row.clip().hash())).toList();
                for (var row:rows) {
                    String mechanism=mechanisms.getOrDefault(phrase,"");
                    provenance.put(row.key(),phrase+(mechanism.isBlank()?"":" / "+mechanism));
                }
                left-=rows.size();
                if (rows.isEmpty()) continue;
                try {
                    var ranked=rank(news,queries,policy,rows);
                    var resolved=ranked.stream().map(pick->materialize(pick,news)).filter(Objects::nonNull).toList();
                    shown.addAll(resolved);
                    if (resolved.stream().anyMatch(this::ready) || shown.size()>=3) break;
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                            .warn("Ранжирование видео #{}: {}",news,
                                    ru.whattrump.newsbot.llm.StructuredOutput.diagnostic(unavailable));
                    break;
                }
            }
            remaining-=capacity-left;
            if (shown.stream().anyMatch(this::ready)) break;
        }
        shown.sort(Comparator.comparing(this::ready).reversed()
                .thenComparing(Comparator.comparingInt(VideoSelection.Pick::score).reversed()));
        if (verified!=null && shown.stream().noneMatch(this::ready))
            org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class).warn(
                    "Нет проверенного видеофайла для новости #{}: TikTok/YouTube кандидаты не прошли доступ, разрешение или MP4-проверку",news);
        if (shown.size()>3) shown.subList(3,shown.size()).clear();
        String version=UUID.randomUUID().toString();
        new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                        Objects.requireNonNull(db.getDataSource()))).executeWithoutResult(status -> {
            db.update("INSERT INTO video_lists VALUES (?,?,?,?)",version,news,policyKey(policy),clock.millis());
            int position=0;
            for (var pick : shown) {
                var clip=pick.clip();
                String context=provenance.get(pick.source()+"/"+clip.id());
                String label=clip.caption()+" | Поиск: "+context;
                db.update("INSERT INTO video_options VALUES(?,?,?,?,?,?,?)",version,++position,
                        pick.source().name(),clip.id(),label,pick.score(),clip.rightsUntil()==null?0:clip.rightsUntil().toEpochMilli());
            }
            db.update("""
                    INSERT INTO video_list_heads VALUES (?,?)
                    ON CONFLICT(news_id) DO UPDATE SET version=excluded.version
                    """,news,version);
        });
    }

    private boolean prepareIndexed(long news,List<String> queries,Policies.Policy policy,
            Map<String,String> provenance,List<VideoSelection.Pick> shown,Set<String> seen,TikTokIndexProvider indexed) {
        var rows=new ArrayList<VideoSelection.Metadata>();
        var batches=new LinkedHashMap<String,List<VideoProvider.Clip>>();
        boolean searxng = searxngConfigured();
        boolean autonomous = steadyfetch || searxng;
        String rankSource = searxng ? "searxng/" : steadyfetch ? "steadyfetch/" : "tiktok-index/";
        if (autonomous) {
            var phrases=queries.stream().filter(phrase->!phrase.isBlank() && phrase.length()<=100
                    && !phrase.contains("://")).distinct().limit(4).toList();
            if (phrases.isEmpty()) return false;
            try {
                var batch = searxng ? new SearxngTikTokSearch(searxngUrl()).searchBatch(phrases,searxngEngine())
                        : new SearxngTikTokSearch.Batch(phrases.size(),
                                new TikTokVideoProvider(db,http,System.getenv("APIFY_TOKEN"),news,
                                        steadyfetchDaily,steadyfetchMonthly).searchBatch(phrases));
                var results = batch.clips();
                var inspected=indexed.inspect(results);
                org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                        .info("{} #{}: запросов {}, ссылок {}, прошли проверку метаданных {}",
                                searxng ? "SearXNG/"+searxngEngine() : rankSource,news,batch.attempts(),
                                results.size(),inspected.size());
                batches.put(String.join(" / ",phrases),inspected);
            } catch (IllegalStateException unavailable) {
                org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                        .warn("Поиск TikTok через {} для новости #{} недоступен",rankSource,news);
                return false;
            }
        }
        var phrases=autonomous ? List.copyOf(batches.keySet()) : queries.stream().distinct().limit(6).toList();
        for (String phrase:phrases) {
            for (var clip:autonomous ? batches.get(phrase) : indexed.search(phrase)) {
                if (rows.size()==12) break;
                var row=new VideoSelection.Metadata(VideoProvider.Source.TIKTOK,clip);
                if (seen.add(row.key())) {
                    rows.add(row);
                    provenance.put(row.key(),phrase);
                }
            }
            if (rows.size()==12) break;
        }
        try {
            var indexedPolicy=autonomous ? new Policies.Policy(policy.id(),policy.weights(),50) : policy;
            for (var pick:rank(news,queries,indexedPolicy,rows,rankSource)) {
                var file=materialize(pick,news,indexed);
                if (file!=null && ready(file)) {
                    shown.add(file);
                    return true;
                }
            }
        } catch (IllegalStateException | IllegalArgumentException unavailable) {
            org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                    .warn("Индекс TikTok для новости #{} недоступен",news);
        }
        return false;
    }

    private boolean ready(VideoSelection.Pick pick) {
        var clip=pick.clip();
        return clip.hash()!=null && clip.rightsUntil()!=null && clip.rightsUntil().isAfter(clock.instant());
    }

    private VideoSelection.Metadata authorize(VideoSelection.Metadata row) {
        var clip=row.clip();
        if (row.source()!=VideoProvider.Source.LIBRARY) {
            var match=db.query("""
                SELECT a.hash,a.seconds,a.rights_until,(SELECT max(at) FROM media_usage WHERE asset=a.id)
                FROM media_assets a WHERE provider=? AND external_id=? AND approved=1 AND rights_until>?
                """,(rs,i)->new VideoProvider.Clip(clip.id(),clip.caption(),rs.getInt(2),clip.views(),rs.getString(1),
                        Instant.ofEpochMilli(rs.getLong(4)),Instant.ofEpochMilli(rs.getLong(3))),
                    row.source().name().toLowerCase(Locale.ROOT),clip.id(),clock.millis());
            if (!match.isEmpty()) {
                row=new VideoSelection.Metadata(row.source(),match.getFirst());
            } else {
                var preview=db.query("""
                    SELECT a.hash,a.seconds,a.preview_until,(SELECT max(at) FROM media_usage WHERE asset=a.id)
                    FROM media_assets a WHERE provider=? AND external_id=? AND preview_allowed=1 AND preview_until>?
                    """,(rs,i)->new VideoProvider.Clip(clip.id(),clip.caption(),rs.getInt(2),clip.views(),rs.getString(1),
                            Instant.ofEpochMilli(rs.getLong(4)),Instant.ofEpochMilli(rs.getLong(3)),clip.downloadUrl(),clip.downloadEnabled()),
                        row.source().name().toLowerCase(Locale.ROOT),clip.id(),clock.millis());
                if (!preview.isEmpty()) row=new VideoSelection.Metadata(row.source(),preview.getFirst());
                else return row;
            }
        }
        var approved=row.clip();
        if (approved.lastUse()!=null && approved.lastUse().plusSeconds(30L*86400).isAfter(clock.instant())) return null;
        if (verified!=null && approved.hash()!=null) {
            try {
                verified.load(approved.hash(),approved.seconds());
            }
            catch (java.io.IOException | IllegalArgumentException missing) { return null; }
        }
        return row;
    }

    private VideoSelection.Pick materialize(VideoSelection.Pick pick,long news) {
        return materialize(pick,news,null);
    }

    private VideoSelection.Pick materialize(VideoSelection.Pick pick,long news,TikTokIndexProvider indexed) {
        var clip=pick.clip();
        if (ready(pick) && db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM editor_video_history WHERE sha256=? AND shown_at>?)",
                Boolean.class,clip.hash(),ru.whattrump.newsbot.store.PublicationLedger.editorCutoff())) return null;
        if (ready(pick) || verified==null) return pick;
        try {
            VerifiedVideo.Acquired file=switch(pick.source()) {
                case TIKTOK -> {
                    if (indexed!=null) yield verified.acquireIndexedTikTok(clip,indexed);
                    if ((!clip.downloadEnabled() || !ApprovedTikTok.directUrl(clip.downloadUrl())) && scrapingMonkeyEnabled) {
                        if (scrapingMonkey==null || scrapingMonkeyLimit<ScrapingMonkeyTikTokMetadata.RUN_CAP_MICRO_USD)
                            throw new java.io.IOException("ScrapingMonkey is enabled without an available metadata budget/client");
                        clip=scrapingMonkey.enrich(clip,news);
                    }
                    if (ApprovedTikTok.directUrl(clip.downloadUrl())) yield verified.acquireTikTok(clip);
                    if (apifyTikTokFilesEnabled && apifyTikTokFileLimit>=ApifyTikTokFileProvider.RUN_CAP_MICRO_USD
                            && apifyTikTokFileProvider!=null)
                        yield apifyTikTokFileProvider.acquire(clip,news,verified);
                    yield verified.acquireTikTok(clip);
                }
                case YOUTUBE -> {
                    var proof=db.queryForList("""
                            SELECT proof FROM media_assets WHERE provider='youtube' AND external_id=?
                              AND approved=0 AND preview_allowed=1 AND preview_until>?
                            """,String.class,clip.id(),clock.millis());
                    if (proof.stream().noneMatch(value->value.startsWith("youtube-file-permission:")
                            && !value.substring("youtube-file-permission:".length()).isBlank()))
                        throw new java.io.IOException("Нет подтверждения прав на получение файла YouTube и редакторскую отправку");
                    yield verified.acquireYouTube(clip,finder);
                }
                case LIBRARY -> throw new java.io.IOException("Library metadata did not resolve to an approved file");
            };
            if (indexed!=null && db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM editor_video_history WHERE sha256=? AND shown_at>?)",
                    Boolean.class,file.hash(),ru.whattrump.newsbot.store.PublicationLedger.editorCutoff())) return null;
            long until=clip.rightsUntil()==null?file.previewUntil().toEpochMilli():
                    Math.min(file.previewUntil().toEpochMilli(),clip.rightsUntil().toEpochMilli());
            db.update("""
                    INSERT INTO media_assets(provider,external_id,caption,tags,seconds,views,hash,proof,rights_until,
                        approved,preview_allowed,preview_until)
                    VALUES(?,?,?,?,?,?,?, ?,0,0,1,?)
                    ON CONFLICT(provider,external_id) DO UPDATE SET caption=excluded.caption,tags=excluded.tags,
                        seconds=excluded.seconds,views=excluded.views,hash=excluded.hash,
                        proof=CASE WHEN media_assets.proof LIKE 'youtube-file-permission:%' THEN media_assets.proof ELSE excluded.proof END,
                        rights_until=0,preview_allowed=CASE WHEN media_assets.approved=1 THEN 0 ELSE 1 END,
                        preview_until=CASE WHEN media_assets.approved=1 THEN 0 ELSE excluded.preview_until END
                    WHERE media_assets.approved=0
                    """,pick.source().name().toLowerCase(Locale.ROOT),clip.id(),clip.caption(),clip.caption().toLowerCase(Locale.ROOT),
                    file.seconds(),clip.views(),file.hash(),"editor preview only; public rights not established",
                    until);
            var cached=new VideoProvider.Clip(clip.id(),clip.caption(),file.seconds(),clip.views(),file.hash(),null,
                    Instant.ofEpochMilli(until),clip.downloadUrl(),clip.downloadEnabled());
            return new VideoSelection.Pick(pick.source(),cached,pick.score());
        } catch (java.io.IOException | IllegalArgumentException blocked) {
            org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class).warn("Кандидат {} видео #{} пропущен: {}",
                    pick.source(),clip.id(),blocked.getMessage());
            return null;
        }
    }

    private List<VideoSelection.Pick> rank(long news,List<String> queries,Policies.Policy policy,
                                           List<VideoSelection.Metadata> rows) {
        return rank(news,queries,policy,rows,"");
    }

    private List<VideoSelection.Pick> rank(long news,List<String> queries,Policies.Policy policy,
                                           List<VideoSelection.Metadata> rows,String source) {
        if (rows.isEmpty()) return List.of();
        Map<String,VideoSelection.Rating> ratings=new HashMap<>();
        if (semantic==null) {
            for (var row:rows) ratings.put(row.key(),rating(queries,row.clip(),policy));
        } else {
            var fingerprint=ru.whattrump.newsbot.util.HashUtil.sha256(rows.toString());
            var context=db.queryForList("SELECT title FROM news WHERE id=?",String.class,news);
            ratings.putAll(semantic.rank(source+"news/"+news+"/"+policyKey(policy)+"/"+fingerprint,
                    String.join(" ",context)+" / "+String.join(" / ",queries)
                            +" / При равной смысловой уместности предпочитай русский звук, русскую озвучку, затем сцены без речи. Не определяй язык по названию.",
                    rows.stream().map(m -> new BatchVideoRanker.Candidate(m.key(),
                            rankCaption(m.clip(),source),
                            m.clip().seconds(),m.clip().views())).toList(),policy,semanticBudget));
        }
        if (autonomousRank(source)) {
            for (var row:rows) {
                var rating=ratings.get(row.key());
                if (rating==null) {
                    org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                            .info("{} #{} ролик {}: нет подтверждённой оценки Flash",source,news,row.clip().id());
                } else {
                    int score=policy.hundredths(rating.scores());
                    org.slf4j.LoggerFactory.getLogger(VideoSuggestions.class)
                            .info("{} #{} ролик {}: балл {}/10000, уверенность {}, порог {}/100",
                                    source,news,row.clip().id(),score,rating.confidence(),policy.threshold());
                }
            }
        }
        double confidenceFloor=confidenceFloor(source);
        return rows.stream().filter(m->ratings.containsKey(m.key())
                        && ratings.get(m.key()).confidence()>=confidenceFloor
                        && (!source.equals("searxng/") || ratings.get(m.key()).scores().getOrDefault("humor",0)>=50))
                .map(m->new VideoSelection.Pick(m.source(),m.clip(),policy.hundredths(ratings.get(m.key()).scores())))
                .filter(p->p.score()>=policy.threshold()*100)
                .sorted(Comparator.comparingInt(VideoSelection.Pick::score).reversed()).toList();
    }

    private static boolean autonomousRank(String source) {
        return source.equals("steadyfetch/") || source.equals("searxng/");
    }

    static double confidenceFloor(String source) {
        return autonomousRank(source) ? .5 : .6;
    }

    private static String rankCaption(VideoProvider.Clip clip,String source) {
        String caption=clip.caption();
        if (autonomousRank(source)) {
            caption=caption.substring(caption.indexOf(' ')+1);
            int metadata=caption.indexOf(" | caption=");
            if (metadata>=0 && metadata>550)
                caption=caption.substring(0,280)+" … "+caption.substring(metadata-250);
        }
        int limit=source.equals("searxng/") ? 790 : autonomousRank(source) ? 650 : 450;
        return caption.substring(0,Math.min(limit,caption.length()));
    }

    /** Local screening from wording and duration. No inference about unobserved content. */
    private VideoSelection.Rating rating(List<String> queries,VideoProvider.Clip clip,Policies.Policy policy) {
        var caption=words(clip.caption());
        double overlap=queries.stream().map(VideoSuggestions::words).filter(x->!x.isEmpty())
                .mapToDouble(q -> (double)q.stream().filter(caption::contains).count()/q.size()).max().orElse(0);
        int score=(int)(overlap*100);
        Map<String,Integer> scores=new HashMap<>();
        policy.weights().keySet().forEach(k -> scores.put(k, switch(k) {
            case "association" -> score;
            case "format","practical" -> clip.seconds()<=60?85:55;
            case "popularity","surprise","emotion","humor" -> 50;
            default -> 50;
        }));
        return new VideoSelection.Rating(overlap,scores);
    }

    private static Set<String> words(String text) {
        return new HashSet<>(List.of(text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip().split(" ")));
    }

    public List<Suggestion> find(long draft) {
        return db.query("""
                SELECT s.version,s.position,s.source,s.asset,s.caption,s.score,
                   EXISTS (SELECT 1 FROM media_assets a WHERE a.hash IS NOT NULL AND
                      ((a.approved=1 AND a.rights_until>?) OR (a.preview_allowed=1 AND a.preview_until>?))
                      AND ((s.source='LIBRARY' AND CAST(a.id AS TEXT)=s.asset)
                           OR (s.source IN ('TIKTOK','YOUTUBE') AND a.provider=lower(s.source) AND a.external_id=s.asset))) AS attachable
                FROM video_options s JOIN video_list_heads h ON h.version=s.version
                JOIN video_lists l ON l.version=h.version JOIN drafts d ON d.news_id=h.news_id
                WHERE d.id=? AND l.policy=? AND d.status='sent'
                  AND (s.source IN ('TIKTOK','YOUTUBE') OR (s.rights_until>? AND EXISTS (
                      SELECT 1 FROM media_assets a WHERE CAST(a.id AS TEXT)=s.asset AND a.approved=1 AND a.rights_until>?)))
                ORDER BY s.position
                """,(rs,i)->{
            String source=rs.getString("source"), asset=rs.getString("asset");
            String url="YOUTUBE".equals(source) && asset.matches("[A-Za-z0-9_-]{11}")
                    ? "https://www.youtube.com/watch?v="+asset : null;
            if ("TIKTOK".equals(source) && asset.matches("[0-9]{5,24}")) {
                String candidate=rs.getString("caption").split(" ",2)[0];
                if (candidate.matches("https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/"+asset)) url=candidate;
            }
            return new Suggestion(rs.getString("version"),rs.getInt("position"),source,asset,rs.getString("caption"),rs.getInt("score"),url,rs.getBoolean("attachable"));
        },clock.millis(),clock.millis(),draft,policyKey(policy()),clock.millis(),clock.millis());
    }

    public record Asset(long id,int position,String hash,int seconds,String version) {}

    public Optional<Asset> nextAsset(long draft) { return assets(draft).stream().findFirst(); }

    public List<Asset> assets(long draft) {
        return db.query("""
                SELECT a.id,s.position,a.hash,a.seconds,s.version FROM video_options s
                JOIN video_list_heads h ON h.version=s.version JOIN video_lists l ON l.version=h.version
                JOIN drafts d ON d.news_id=h.news_id
                JOIN media_assets a ON ((s.source='LIBRARY' AND CAST(a.id AS TEXT)=s.asset)
                      OR (s.source IN ('TIKTOK','YOUTUBE') AND a.provider=lower(s.source) AND a.external_id=s.asset))
                WHERE d.id=? AND l.policy=? AND d.status IN ('new','sent')
                    AND ((a.approved=1 AND a.rights_until>?) OR (a.preview_allowed=1 AND a.preview_until>?)) AND s.rights_until>?
                    AND NOT EXISTS (SELECT 1 FROM editor_video_history eh WHERE eh.sha256=a.hash AND eh.shown_at>?)
                    AND a.hash IS NOT NULL AND s.position>coalesce(
                         (SELECT position FROM draft_media_choice WHERE draft_id=d.id AND list_version=s.version),0)
                    AND NOT EXISTS (SELECT 1 FROM editorial_events
                            WHERE action='MEME_REJECT/'||d.id||'/'||s.version||'/'||s.position)
                ORDER BY s.position LIMIT 3
                """,(rs,i)->new Asset(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getInt(4),rs.getString(5)),
                draft,policyKey(policy()),clock.millis(),clock.millis(),clock.millis(),
                ru.whattrump.newsbot.store.PublicationLedger.editorCutoff());
    }

    public Optional<Asset> currentAsset(long draft) {
        return db.query("""
                SELECT a.id,dc.position,a.hash,a.seconds,dc.list_version FROM draft_media_choice dc
                JOIN media_assets a ON a.id=dc.asset_id WHERE dc.draft_id=?
                AND ((a.approved=1 AND a.rights_until>?) OR (a.preview_allowed=1 AND a.preview_until>?)) AND a.hash=dc.sha256
                """,(rs,i)->new Asset(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getInt(4),rs.getString(5)),
                draft,clock.millis(),clock.millis()).stream().findFirst();
    }

    public Optional<Integer> currentPosition(long draft) {
        return db.queryForList("SELECT position FROM draft_media_choice WHERE draft_id=?",Integer.class,draft)
                .stream().findFirst();
    }

    @Transactional
    public boolean feedback(long draft,int position,boolean approve,String reason) {
        return feedback(draft,position,approve,reason,null);
    }

    @Transactional
    public boolean feedback(long draft,int position,boolean approve,String reason,String version) {
        if (reason!=null && reason.length()>300) throw new IllegalArgumentException("До 300 символов причины");
        String decision=approve?"MEME_APPROVE":"MEME_REJECT";
        return db.update("""
                INSERT INTO editorial_events(action,cluster,body,kind,asset,reason,at)
                SELECT ?||'/'||d.id||'/'||s.version||'/'||s.position,
                  coalesce(nullif(n.hash,''),'news/'||n.id),
                  substr(coalesce(n.title,''),1,80)||' / '||substr(s.caption,instr(s.caption,' | Поиск: '),140)
                    ||' / '||substr(s.caption,1,300),?,s.source||'/'||s.asset,?,?
                FROM video_options s JOIN video_lists l ON l.version=s.version
                JOIN drafts d ON d.news_id=l.news_id JOIN news n ON n.id=l.news_id
                WHERE d.id=? AND d.status='sent' AND s.position=? AND s.rights_until>?
                  AND s.version=coalesce(?,(SELECT version FROM video_list_heads WHERE news_id=n.id))
                  AND (? IS NOT NULL OR l.policy=?)
                  AND EXISTS (SELECT 1 FROM media_assets a WHERE
                    ((a.approved=1 AND a.rights_until>?) OR (a.preview_allowed=1 AND a.preview_until>?))
                    AND ((s.source='LIBRARY' AND CAST(a.id AS TEXT)=s.asset)
                         OR (s.source IN ('TIKTOK','YOUTUBE') AND a.provider=lower(s.source) AND a.external_id=s.asset)))
                ON CONFLICT(action) DO NOTHING
                """,decision,decision,reason,clock.millis(),draft,position,clock.millis(),
                version,version,policyKey(policy()),clock.millis(),clock.millis())==1;
    }
}

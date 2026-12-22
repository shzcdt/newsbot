package ru.whattrump.newsbot.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.bot.Publisher;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.pipeline.CycleService;
import ru.whattrump.newsbot.pipeline.DigestService;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Mission Control: REST для панели (http://localhost:8080).
 * Панель без авторизации — сервер слушает только 127.0.0.1, на сервер ходят
 * через SSH-туннель (ssh -L 8080:localhost:8080).
 */
@RestController
public class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);

    private final AppProperties props;
    private final RuntimeSettings runtime;
    private final CycleService cycle;
    private final DigestService digest;
    private final Publisher publisher;
    private final BotService bot;
    private final DraftRepository draftRepo;
    private final NewsRepository newsRepo;
    private final ru.whattrump.newsbot.video.VideoSuggestions suggestions;
    private final ru.whattrump.newsbot.store.PublicationLedger ledger;
    private final boolean publishEnabled;   // статический предохранитель app.publish-enabled

    /** Долгие задачи (цикл/дайджест) — в фоне, панель не подвисает */
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dashboard-run");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);

    public DashboardController(AppProperties props, RuntimeSettings runtime, CycleService cycle,
                               DigestService digest, Publisher publisher, BotService bot,
                               DraftRepository draftRepo, NewsRepository newsRepo,
                               ru.whattrump.newsbot.video.VideoSuggestions suggestions,
                               ru.whattrump.newsbot.store.PublicationLedger ledger,
                               @Value("${app.publish-enabled:false}") boolean publishEnabled) {
        this.props = props;
        this.runtime = runtime;
        this.cycle = cycle;
        this.digest = digest;
        this.publisher = publisher;
        this.bot = bot;
        this.draftRepo = draftRepo;
        this.suggestions = suggestions;
        this.ledger=ledger;
        this.newsRepo = newsRepo;
        this.publishEnabled = publishEnabled;
    }

    // ── Обзор ────────────────────────────────────────────────────

    @GetMapping("/api/overview")
    public Map<String, Object> overview() {
        LocalDateTime from = LocalDate.now(ZoneId.of(props.timezone()))
                .atStartOfDay(ZoneId.of(props.timezone())).toInstant()
                .atOffset(ZoneOffset.UTC).toLocalDateTime();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("paused", runtime.isPaused());
        m.put("publishMode", runtime.publishMode());
        m.put("publishEnabled", publishEnabled);
        m.put("videoEnabled", runtime.videoEnabled());
        m.put("botEnabled", bot.enabled());
        m.put("channel", props.channelUsername());
        m.put("timezone", props.timezone());
        m.put("window", Map.of(
                "start", props.window().start().toString(),
                "end", props.window().end().toString(),
                "days", props.window().days()));
        m.put("cycleCron", props.cycleCron());
        m.put("digestCron", props.digestCron());
        m.put("publishedToday", draftRepo.findByStatus("published").stream()
                .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count());
        m.put("rejectedToday", draftRepo.findByStatus("rejected").stream()
                .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count());
        m.put("queueDrafts", draftRepo.findByStatus("new").size()
                + draftRepo.findByStatus("sent").size());
        m.put("freshNews", newsRepo.findByStatus("new").size());
        m.put("lastCycleAt", runtime.lastCycleAt());
        m.put("lastCycleInfo", runtime.lastCycleInfo());
        return m;
    }

    // ── Публикации и очередь ─────────────────────────────────────

    @GetMapping("/api/published")
    public List<Map<String, Object>> published(@RequestParam(defaultValue = "30") int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Draft d : draftRepo.findByStatus("published")) {
            out.add(draftView(d));
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    @GetMapping("/api/drafts")
    public List<Map<String, Object>> drafts() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Draft d : draftRepo.findByStatus("new")) {
            out.add(draftView(d));
        }
        for (Draft d : draftRepo.findByStatus("sent")) {
            out.add(draftView(d));
        }
        return out;
    }

    @GetMapping("/api/news")
    public List<Map<String, Object>> news(@RequestParam(defaultValue = "100") int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (News n : newsRepo.findByStatus("new")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n.getId());
            m.put("source", n.getSource());
            m.put("title", n.getTitle());
            m.put("url", n.getUrl());
            m.put("publishedAt", n.getPublishedAt() == null ? null : n.getPublishedAt().toString());
            out.add(m);
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    /** Локальное видео черновика для <video> в панели */
    @GetMapping("/api/drafts/{id}/video")
    public ResponseEntity<byte[]> draftVideo(@PathVariable Long id) {
        Draft draft = draftRepo.findById(id).orElse(null);
        if (draft==null || !ledger.hasApprovedVideo(id)) return ResponseEntity.notFound().build();
        var media=ledger.media(draft);
        if (media==null || !"video".equals(media.kind())) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE,"video/mp4").body(media.payload());
    }

    /** Удалить наш пост из канала (всплыл плохим). Черновик сохраняется в истории */
    @PostMapping("/api/drafts/{id}/delete")
    public Map<String, Object> deletePost(@PathVariable Long id) {
        Draft d = draftRepo.findById(id).orElse(null);
        boolean ok = d != null && publisher.deleteChannelPost(d);
        if (ok) {
            d.setStatus("rejected");
            draftRepo.save(d);
        }
        return Map.of("ok", ok);
    }

    // ── Источники ────────────────────────────────────────────────

    @GetMapping("/api/sources")
    public List<Map<String, Object>> sources() {
        List<String> disabled = runtime.disabledSources();
        return props.sources().stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", s.name());
            m.put("type", s.type());
            m.put("url", s.url());
            m.put("lang", s.lang());
            m.put("weight", s.weight());
            m.put("disabled", disabled.contains(s.name()));
            return m;
        }).toList();
    }

    @PostMapping("/api/sources/toggle")
    public Map<String, Object> toggleSource(@RequestBody Map<String, String> body) {
        String name = body.getOrDefault("name", "");
        boolean disable = Boolean.parseBoolean(body.getOrDefault("disabled", "false"));
        boolean known = props.sources().stream().anyMatch(s -> name.equals(s.name()));
        if (!known) {
            return Map.of("ok", false, "error", "unknown source");
        }
        runtime.setSourceDisabled(name, disable);
        return Map.of("ok", true, "name", name, "disabled", disable);
    }

    // ── Настройки ────────────────────────────────────────────────

    @PostMapping("/api/pause")
    public Map<String, Object> pause(@RequestBody Map<String, Object> body) {
        boolean paused = Boolean.parseBoolean(String.valueOf(body.getOrDefault("paused", "false")));
        runtime.setPaused(paused);
        return Map.of("ok", true, "paused", paused);
    }

    @PostMapping("/api/settings")
    public Map<String, Object> settings(@RequestBody Map<String, Object> body) {
        if (body.containsKey("publishMode")) {
            runtime.setPublishMode(String.valueOf(body.get("publishMode")));
        }
        if (body.containsKey("videoEnabled")) {
            runtime.setVideoEnabled(Boolean.parseBoolean(String.valueOf(body.get("videoEnabled"))));
        }
        return Map.of("ok", true,
                "publishMode", runtime.publishMode(),
                "videoEnabled", runtime.videoEnabled());
    }

    @GetMapping("/api/drafts/{id}/suggestions")
    public List<ru.whattrump.newsbot.video.VideoSuggestions.Suggestion> suggestions(@PathVariable Long id) {
        return suggestions.find(id);
    }

    @GetMapping("/api/rankers")
    public Map<String,Object> ranking() {
        String video = "video-v2".equals(runtime.get("ranker.video.policy")) ? "video-v2" : "video-v1";
        return Map.of("videoPolicy",video,"videoThreshold",
                ru.whattrump.newsbot.ranking.NewsAssessment.threshold(runtime,"ranker.video.threshold",70),
                "newsPolicies",List.of("news-v1","news-v2"));
    }

    @PostMapping("/api/rankers")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<Map<String,Object>> ranking(@RequestBody Map<String,Object> request) {
        Object policy = request.get("videoPolicy");
        if (!"video-v1".equals(policy) && !"video-v2".equals(policy))
            return ResponseEntity.badRequest().body(Map.of("error","invalid_video_policy"));
        Object threshold=request.get("videoThreshold");
        if (!(threshold instanceof Integer number) || number<0 || number>100)
            return ResponseEntity.badRequest().body(Map.of("error","invalid_video_threshold"));
        runtime.put("ranker.video.threshold",threshold.toString());
        runtime.put("ranker.video.policy",policy.toString());
        return ResponseEntity.ok(ranking());
    }

    @GetMapping("/api/passport")
    public Map<String, Object> passport() {
        return Map.of("content", runtime.passport() == null ? "" : runtime.passport());
    }

    @PostMapping("/api/passport")
    public Map<String, Object> passport(@RequestBody Map<String, String> body) {
        runtime.setPassport(body.getOrDefault("content", null));
        return Map.of("ok", true);
    }

    // ── Ручной запуск ───────────────────────────────────────────

    @PostMapping("/api/run")
    public Map<String, Object> run(@RequestBody Map<String, String> body) {
        String what = body.getOrDefault("what", "cycle");
        if (!running.compareAndSet(false, true)) {
            return Map.of("ok", false, "error", "уже выполняется");
        }
        pool.submit(() -> {
            try {
                if ("digest".equals(what)) {
                    digest.runDigest();
                } else {
                    cycle.runCycle(true);
                }
            } catch (Exception e) {
                log.error("Ручной запуск {} упал", what, e);
            } finally {
                running.set(false);
            }
        });
        return Map.of("ok", true, "started", what);
    }

    // ── helpers ──────────────────────────────────────────────────

    private Map<String, Object> draftView(Draft d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("newsId", d.getNewsId());
        m.put("text", d.getText());
        m.put("imageUrl", d.getImageUrl());
        m.put("hasVideo", ledger.hasApprovedVideo(d.getId()));
        m.put("status", d.getStatus());
        m.put("channelMessageId", d.getChannelMessageId());
        m.put("channelUrl", d.getChannelMessageId() == null ? null
                : "https://t.me/" + props.channelUsername() + "/" + d.getChannelMessageId());
        m.put("createdAt", d.getCreatedAt() == null ? null : d.getCreatedAt().toString());
        return m;
    }
}

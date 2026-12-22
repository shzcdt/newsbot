package ru.whattrump.newsbot.pipeline;

import org.slf4j.Logger;
import ru.whattrump.newsbot.ranking.ShadowReplay;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.image.OgImageFetcher;
import ru.whattrump.newsbot.ingest.DedupService;
import ru.whattrump.newsbot.ingest.IngestService;
import ru.whattrump.newsbot.llm.FactValidator;
import ru.whattrump.newsbot.llm.RewriteService;
import ru.whattrump.newsbot.ops.AlertService;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;
import ru.whattrump.newsbot.video.VideoFinder;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Один цикл: сбор → фильтры → дедуп → ранжирование → рерайт → валидация →
 * мем-видео → черновик редактору (admin/manual) с подтверждением.
 */
@Service
public class CycleService {

    private static final Logger log = LoggerFactory.getLogger(CycleService.class);

    private final AppProperties props;
    private final IngestService ingest;
    private final ShadowReplay shadow;
    private final CandidateLease leases;
    private final AssociationPreview associations;
    private final ru.whattrump.newsbot.ranking.NewsAssessment assessment;
    private final DedupService dedup;
    private final RewriteService rewrite;
    private final FactValidator validator;
    private final OgImageFetcher ogImage;
    private final VideoFinder videos;
    private final BotService botService;
    private final AlertService alerts;
    private final RuntimeSettings runtime;
    private final NewsRepository newsRepo;
    private final DraftRepository draftRepo;

    public CycleService(AppProperties props, IngestService ingest, DedupService dedup,
                        RewriteService rewrite, FactValidator validator, OgImageFetcher ogImage,
                        VideoFinder videos, BotService botService,
                        AlertService alerts, RuntimeSettings runtime,
                        NewsRepository newsRepo, DraftRepository draftRepo, ShadowReplay shadow, CandidateLease leases, AssociationPreview associations, ru.whattrump.newsbot.ranking.NewsAssessment assessment) {
        this.props = props;
        this.shadow = shadow;
        this.leases = leases;
        this.associations = associations;
        this.assessment = assessment;
        this.ingest = ingest;
        this.dedup = dedup;
        this.rewrite = rewrite;
        this.validator = validator;
        this.ogImage = ogImage;
        this.videos = videos;
        this.botService = botService;
        this.alerts = alerts;
        this.runtime = runtime;
        this.newsRepo = newsRepo;
        this.draftRepo = draftRepo;
    }

    /** @return сколько черновиков отправлено; -1 — цикл упал */
    public int runCycle(boolean ignoreWindow) {
        if (runtime.pilot()) return 0;
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of(props.timezone()));
        if (!ignoreWindow && !props.inWindow(now)) {
            log.info("Вне рабочего окна ({} {}) — цикл пропущен",
                    now.getDayOfWeek(), now.toLocalTime());
            return 0;
        }
        try {
            IngestService.IngestStats st = ingest.ingest();

            List<News> candidates = candidatesWithinHours(3);
            log.info("Кандидатов: {} из {} новых в базе", candidates.size(), newsRepo.countByStatus("new"));

            List<DedupService.Candidate> passed = dedup.filter(candidates);
            List<DedupService.Candidate> ranked = order(passed,props.window().postsPerCycle());

            int sent = 0;
            for (DedupService.Candidate c : ranked) {
                if (processCandidate(c)) {
                    sent++;
                }
            }
            log.info("Цикл завершён: отправлено {} черновиков", sent);
            runtime.markCycle("sent=" + sent + ", кандидатов=" + candidates.size()
                    + ", новых=" + st.added());
            return sent;
        } catch (Exception e) {
            log.error("Цикл упал", e);
            alerts.alert("Цикл упал: " + e.getMessage());
            runtime.markCycle("error: " + e.getMessage());
            return -1;
        }
    }

    /** Полная обработка одного кандидата: рерайт → валидация → видео → черновик/публикация.
     *  true = черновик ушёл редактору */
    public boolean processCandidate(DedupService.Candidate c) {
        News n = c.news();
        String owner=leases.claim(n.getId(),java.time.Instant.now());
        if (owner==null) return false;
        try {
            return prepare(c,owner);
        } finally {
            leases.releasePreparation(n.getId(),owner);
            leases.finishDelivery(n.getId(),owner);
        }
    }

    private boolean prepare(DedupService.Candidate c,String owner) {
        News n = c.news();
        RewriteService.Result r = rewrite.rewrite(n, c.similarTitles());
        if (r.duplicate()) {
            n.setStatus("duplicate");
            newsRepo.save(n);
            return false;
        }
        if (!r.ok()) {
            return false; // остаётся 'new' — попробуем позже
        }
        if (!validator.isValid(n.getTitle(), n.getText(), r.text())) {
            log.warn("Валидатор фактов: пост по «{}» потерял цифры — не отправляю", n.getTitle());
            alerts.alert("Рерайт потерял факты из новости, пост не отправлен: " + n.getTitle());
            return false;
        }

        Draft d = new Draft();
        d.setNewsId(n.getId());
        d.setText(r.text());
        d.setStatus("new");
        d.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));

        associations.observe(n);

        if (d.getVideoPath() == null) {
            String image = n.getImageUrl();
            if (image == null && isRss(n) && !associations.enabled()) {
                image = ogImage.fetch(n.getUrl());
            }
            d.setImageUrl(image);
        }

        if (!botService.enabled()) {
            botService.sendDraft(d,n);
            return false;
        }
        if (!leases.startDelivery(n.getId(),owner,java.time.Instant.now())) return false;
        draftRepo.save(d);
        botService.sendDraft(d, n);
        return "sent".equals(n.getStatus());
    }

    public Optional<String> rewriteForModeration(News news) {
        var result=rewrite.rewrite(news,List.of());
        return result.ok() && validator.isValid(news.getTitle(),news.getText(),result.text())
                ? Optional.of(result.text()) : Optional.empty();
    }

    /** Кнопки «Ещё»/«Новый пост»/повтор после «Отклонить»: следующая лучшая новость — черновиком.
     *  Работает в любое время (по запросу окно не проверяется). Приоритет: американские (lang: en),
     *  затем лучшие по score. Сначала ищем за 3 часа, затем за сутки. */
    public void sendNextDraft() {
        if (runtime.pilot()) return;
        try {
            for (int hours : new int[]{3, 24}) {
                List<DedupService.Candidate> passed = dedup.filter(candidatesWithinHours(hours));
                for (var candidate : order(passed,1)) {
                    if (processCandidate(candidate)) return;
                }
            }
            botService.notifyEditor("Свежих новостей пока нет — источники молчат. Загляните позже.");
        } catch (Exception e) {
            log.error("«Ещё»: не удалось собрать черновик", e);
            alerts.alert("«Ещё» не сработало: " + e.getMessage());
        }
    }

    public boolean sendPilotVideoPreview(long id) {
        if (!runtime.validPilot() || !botService.enabled())
            throw new IllegalStateException("Неверная конфигурация пилота");
        var news=newsRepo.findById(id).orElseThrow();
        var text=draftRepo.findAll().stream().filter(d -> java.util.Objects.equals(d.getNewsId(),id))
                .max(java.util.Comparator.comparing(Draft::getId)).orElseThrow().getText();
        associations.observe(news);
        var draft=new Draft();
        draft.setNewsId(id);
        draft.setText(text);
        draft.setStatus("new");
        draft.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        draftRepo.save(draft);
        botService.sendDraft(draft,news);
        return "sent".equals(draft.getStatus());
    }

    public int runPilot(List<Long> ids) {
        if (!runtime.validPilot() || !botService.enabled() || ids.isEmpty() || ids.size()>10 ||
                new java.util.HashSet<>(ids).size()!=ids.size() || !"shadow".equals(assessment.mode())
                || !associations.enabled()) throw new IllegalStateException("Неверная конфигурация пилота");
        var selected=ids.stream().map(id->newsRepo.findById(id).orElseThrow()).toList();
        if (selected.stream().anyMatch(n->n.getPublishedAt()==null ||
                !java.util.Set.of("new","sent","duplicate").contains(n.getStatus())))
            throw new IllegalStateException("Манифест содержит неподходящий материал");
        var candidates=dedup.filter(selected.stream().filter(n->"new".equals(n.getStatus()) && ingest.accepts(n)).toList());
        int processed=0;
        for (var candidate:order(candidates,10)) if (processCandidate(candidate)) processed++;
        return processed;
    }

    private Comparator<DedupService.Candidate> legacyOrder() {
        return Comparator.comparing((DedupService.Candidate c)->isEnglish(c.news())?0:1)
                .thenComparing(c->score(c.news()),Comparator.reverseOrder());
    }

    static List<DedupService.Candidate> stratified(List<DedupService.Candidate> ordered,int limit) {
        var groups=new java.util.LinkedHashMap<String,java.util.ArrayDeque<DedupService.Candidate>>();
        ordered.forEach(c->groups.computeIfAbsent(c.news().getSource(),k->new java.util.ArrayDeque<>()).add(c));
        var sample=new java.util.ArrayList<DedupService.Candidate>();
        while (sample.size()<limit && !groups.isEmpty()) {
            var next=groups.values().iterator();
            while(next.hasNext() && sample.size()<limit) {
                var group=next.next();
                sample.add(group.removeFirst());
                if (group.isEmpty()) next.remove();
            }
        }
        return sample;
    }

    List<DedupService.Candidate> order(List<DedupService.Candidate> passed,int limit) {
        var legacy=passed.stream().sorted(legacyOrder()).toList();
        var bySource=new java.util.ArrayList<>(legacy);
        var sourceNames=new java.util.ArrayList<>(legacy.stream().map(c->java.util.Objects.toString(c.news().getSource(),"")).distinct().toList());
        if (!sourceNames.isEmpty()) {
            int offset=Math.floorMod(java.time.LocalDate.now(ZoneOffset.UTC).toEpochDay(),sourceNames.size());
            java.util.Collections.rotate(sourceNames,-offset);
            bySource.sort(Comparator.comparingInt(c->sourceNames.indexOf(java.util.Objects.toString(c.news().getSource(),""))));
        }
        var pool=stratified(bySource,12);
        shadow.observe(pool);
        String mode=assessment.mode();
        if ("off".equals(mode)) return legacy.stream().limit(limit).toList();
        boolean shadowMode="shadow".equals(mode);
        var scored=new java.util.LinkedHashMap<DedupService.Candidate,Integer>();
        if (!shadowMode) legacy.stream().filter(c->assessment.isRestored(c.news().getId()))
                .limit(limit).forEach(c->scored.put(c,10001));
        for (var c:pool) {
            if (scored.containsKey(c)) continue;
            var result=assessment.evaluate(c.news(),mode);
            if ("pass".equals(result.route())) scored.put(c,result.score());
            else if (!shadowMode) assessment.hold(c.news().getId(),result.route());
        }
        if (shadowMode) return legacy.stream().limit(limit).toList();
        return scored.entrySet().stream().sorted(java.util.Map.Entry.<DedupService.Candidate,Integer>comparingByValue()
                .reversed().thenComparing(java.util.Map.Entry::getKey,legacyOrder()))
                .limit(limit).map(java.util.Map.Entry::getKey).toList();
    }

    /** Новые (status=new) материалы за последние N часов */
    private List<News> candidatesWithinHours(int hours) {
        LocalDateTime cutoff = LocalDateTime.now(ZoneOffset.UTC).minusHours(hours);
        return newsRepo.findCandidates(cutoff.format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME));
    }

    /** Свежесть × вес источника */
    private double score(News n) {
        double weight = props.weightOf(n.getSource());
        long ageMin = n.getPublishedAt() == null ? 0
                : Duration.between(n.getPublishedAt(), LocalDateTime.now(ZoneOffset.UTC)).toMinutes();
        return weight * 1.0 / (1 + ageMin / 30.0);
    }

    private boolean isRss(News n) {
        return props.sources() == null || props.sources().stream()
                .filter(s -> s.name() != null && s.name().equals(n.getSource()))
                .findFirst()
                .map(s -> "rss".equalsIgnoreCase(s.type()))
                .orElse(true);
    }

    /** Американские источники в конфиге помечены lang: en (NYT, CNN, Fox) — они получают приоритет очереди */
    private boolean isEnglish(News n) {
        if (props.sources() == null) {
            return false;
        }
        return props.sources().stream()
                .filter(s -> s.name() != null && s.name().equals(n.getSource()))
                .findFirst()
                .map(s -> "en".equalsIgnoreCase(s.lang()))
                .orElse(false);
    }
}

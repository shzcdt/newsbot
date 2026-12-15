package ru.whattrump.newsbot.pipeline;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.bot.Publisher;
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
 * мем-видео → черновик редактору (admin/manual) или сразу в канал (auto).
 */
@Service
public class CycleService {

    private static final Logger log = LoggerFactory.getLogger(CycleService.class);

    private final AppProperties props;
    private final IngestService ingest;
    private final DedupService dedup;
    private final RewriteService rewrite;
    private final FactValidator validator;
    private final OgImageFetcher ogImage;
    private final VideoFinder videos;
    private final BotService botService;
    private final Publisher publisher;
    private final AlertService alerts;
    private final RuntimeSettings runtime;
    private final NewsRepository newsRepo;
    private final DraftRepository draftRepo;

    public CycleService(AppProperties props, IngestService ingest, DedupService dedup,
                        RewriteService rewrite, FactValidator validator, OgImageFetcher ogImage,
                        VideoFinder videos, BotService botService, @Lazy Publisher publisher,
                        AlertService alerts, RuntimeSettings runtime,
                        NewsRepository newsRepo, DraftRepository draftRepo) {
        this.props = props;
        this.ingest = ingest;
        this.dedup = dedup;
        this.rewrite = rewrite;
        this.validator = validator;
        this.ogImage = ogImage;
        this.videos = videos;
        this.botService = botService;
        this.publisher = publisher;
        this.alerts = alerts;
        this.runtime = runtime;
        this.newsRepo = newsRepo;
        this.draftRepo = draftRepo;
    }

    /** @return сколько черновиков отправлено; -1 — цикл упал */
    public int runCycle(boolean ignoreWindow) {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of(props.timezone()));
        if (!ignoreWindow && !props.inWindow(now)) {
            log.info("Вне рабочего окна ({} {}) — цикл пропущен",
                    now.getDayOfWeek(), now.toLocalTime());
            return 0;
        }
        try {
            IngestService.IngestStats st = ingest.ingest();

            List<News> candidates = candidatesWithinHours(3);
            log.info("Кандидатов: {} из {} новых в базе", candidates.size(), newsRepo.findByStatus("new").size());

            List<DedupService.Candidate> passed = dedup.filter(candidates);
            List<DedupService.Candidate> ranked = passed.stream()
                    .sorted(Comparator
                            .comparing((DedupService.Candidate c) -> isEnglish(c.news()) ? 0 : 1)
                            .thenComparing(c -> score(c.news()), Comparator.reverseOrder()))
                    .limit(props.window().postsPerCycle())
                    .toList();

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
     *  true = черновик ушёл редактору (или в канал в режиме auto) */
    public boolean processCandidate(DedupService.Candidate c) {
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

        // Мем-видео под тему (yt-dlp/YouTube); нашлось — без og:image
        if (runtime.videoEnabled()) {
            videos.findFor(n.getTitle()).ifPresent(f -> d.setVideoPath(f.getAbsolutePath()));
        }
        if (d.getVideoPath() == null) {
            String image = n.getImageUrl();
            if (image == null && isRss(n)) {
                image = ogImage.fetch(n.getUrl());
            }
            d.setImageUrl(image);
        }

        draftRepo.save(d);

        if ("auto".equalsIgnoreCase(runtime.publishMode())) {
            publisher.publish(d);   // внутри: publish-enabled, пауза, деградация видео→фото→текст
            return d.getStatus() != null && d.getStatus().equals("published");
        }
        botService.sendDraft(d, n);
        return true;
    }

    /** Кнопки «Ещё»/«Новый пост»/повтор после «Отклонить»: следующая лучшая новость — черновиком.
     *  Работает в любое время (по запросу окно не проверяется). Приоритет: американские (lang: en),
     *  затем лучшие по score. Сначала ищем за 3 часа, затем за сутки. */
    public void sendNextDraft() {
        try {
            for (int hours : new int[]{3, 24}) {
                List<DedupService.Candidate> passed = dedup.filter(candidatesWithinHours(hours));
                // сначала лучшая американская (lang: en), при её отсутствии — любая лучшая
                Optional<DedupService.Candidate> best = passed.stream()
                        .filter(c -> isEnglish(c.news()))
                        .max(Comparator.comparingDouble(c -> score(c.news())));
                if (best.isEmpty()) {
                    best = passed.stream()
                            .max(Comparator.comparingDouble(c -> score(c.news())));
                }
                if (best.isPresent()) {
                    if (processCandidate(best.get())) {
                        return;
                    }
                    botService.notifyEditor("Эта новость отсеялась (дубль/факты). Нажмите «Ещё» снова.");
                    return;
                }
            }
            botService.notifyEditor("Свежих новостей пока нет — источники молчат. Загляните позже.");
        } catch (Exception e) {
            log.error("«Ещё»: не удалось собрать черновик", e);
            alerts.alert("«Ещё» не сработало: " + e.getMessage());
        }
    }

    /** Новые (status=new) материалы за последние N часов */
    private List<News> candidatesWithinHours(int hours) {
        LocalDateTime cutoff = LocalDateTime.now(ZoneOffset.UTC).minusHours(hours);
        return newsRepo.findByStatus("new").stream()
                .filter(n -> n.getPublishedAt() != null && n.getPublishedAt().isAfter(cutoff))
                .toList();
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

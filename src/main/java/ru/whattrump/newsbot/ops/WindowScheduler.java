package ru.whattrump.newsbot.ops;

import com.pengrad.telegrambot.request.SendMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ingest.IngestService;
import ru.whattrump.newsbot.pipeline.CycleService;
import ru.whattrump.newsbot.pipeline.DigestService;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** Планировщик: циклы в рабочем окне, часовой ингест (корм для дайджеста и дедупа), дайджест, сводка */
@Component
public class WindowScheduler {

    private static final Logger log = LoggerFactory.getLogger(WindowScheduler.class);

    private final AppProperties props;
    private final CycleService cycle;
    private final DigestService digest;
    private final IngestService ingest;
    private final BotService bot;
    private final DraftRepository drafts;
    private final RuntimeSettings runtime;

    public WindowScheduler(AppProperties props, CycleService cycle, DigestService digest,
                           IngestService ingest, BotService bot, DraftRepository drafts, RuntimeSettings runtime) {
        this.props = props;
        this.cycle = cycle;
        this.digest = digest;
        this.ingest = ingest;
        this.bot = bot;
        this.drafts = drafts;
        this.runtime=runtime;
    }

    @Scheduled(cron = "${app.cycle-cron}", zone = "${app.timezone}")
    public void cycle() {
        cycle.runCycle(false);
    }

    /** Часовой ингест: набивает news всю неделю — дайджест и дедуп видят полную картину */
    @Scheduled(cron = "${app.ingest-cron}", zone = "${app.timezone}")
    public void ingest() {
        if (runtime.pilot()) return;
        try {
            ingest.ingest();
        } catch (Exception e) {
            log.warn("Часовой ингест упал: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "${app.digest-cron}", zone = "${app.timezone}")
    public void digest() {
        digest.runDigest();
    }

    /** Вечерняя сводка: сколько опубликовали и отклонили за день */
    @Scheduled(cron = "0 0 21 * * MON-FRI", zone = "${app.timezone}")
    public void eveningSummary() {
        if (runtime.pilot()) return;
        try {
            ZonedDateTime startLocal = LocalDate.now(ZoneId.of(props.timezone())).atStartOfDay(ZoneId.of(props.timezone()));
            var from = startLocal.toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime();
            long published = drafts.findByStatus("published").stream()
                    .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count();
            long rejected = drafts.findByStatus("rejected").stream()
                    .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count();
            String msg = "📊 За день: опубликовано " + published + ", отклонено " + rejected;
            log.info(msg);
            if (bot.enabled()) {
                bot.execute(new SendMessage(String.valueOf(props.editorChatId()), msg));
            }
        } catch (Exception e) {
            log.warn("Сводка не удалась: {}", e.getMessage());
        }
    }
}

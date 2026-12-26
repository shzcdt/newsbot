package ru.whattrump.newsbot.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ingest.IngestService;
import ru.whattrump.newsbot.ingest.TopicFilter;
import ru.whattrump.newsbot.llm.EmbeddingClient;
import ru.whattrump.newsbot.pipeline.CycleService;
import ru.whattrump.newsbot.source.SourceItem;
import ru.whattrump.newsbot.source.TelegramSourceReader;
import ru.whattrump.newsbot.store.EmbedUtil;
import ru.whattrump.newsbot.store.OwnPost;
import ru.whattrump.newsbot.store.OwnPostRepository;
import ru.whattrump.newsbot.store.SeenHash;
import ru.whattrump.newsbot.store.SeenHashRepository;
import ru.whattrump.newsbot.util.HashUtil;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * CLI-режимы:
 *   --ingest         разово собрать новости в базу и выйти
 *   --run-once       разово полный цикл (сбор+рерайт+черновики), без окна
 *   --bootstrap-own  заполнить own_posts историей своего канала
 * Без флагов — обычный режим: бот + планировщик.
 */
@Component
public class CliRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CliRunner.class);

    private final JdbcTemplate jdbc;
    private final IngestService ingest;
    private final CycleService cycle;
    private final TelegramSourceReader tg;
    private final AppProperties props;
    private final OwnPostRepository ownRepo;
    private final SeenHashRepository seenRepo;
    private final EmbeddingClient embeddings;
    private final TopicFilter topicFilter;
    private final RuntimeSettings runtime;

    public CliRunner(JdbcTemplate jdbc, IngestService ingest, CycleService cycle,
                     TelegramSourceReader tg, AppProperties props, OwnPostRepository ownRepo,
                     SeenHashRepository seenRepo, EmbeddingClient embeddings, TopicFilter topicFilter, RuntimeSettings runtime) {
        this.jdbc = jdbc;
        this.ingest = ingest;
        this.cycle = cycle;
        this.tg = tg;
        this.props = props;
        this.ownRepo = ownRepo;
        this.seenRepo = seenRepo;
        this.embeddings = embeddings;
        this.topicFilter = topicFilter;
        this.runtime=runtime;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbc.execute("PRAGMA journal_mode=WAL");
        } catch (Exception e) {
            log.warn("WAL не включился: {}", e.getMessage());
        }

        if (args.containsOption("init-pilot-db")) {
            System.exit(0);
        }
        if (args.containsOption("pilot-news-ids")) {
            var values=args.getOptionValues("pilot-news-ids");
            if (values==null || values.size()!=1) throw new IllegalArgumentException("Нужен один манифест из 1–10 ID");
            var ids=java.util.Arrays.stream(values.getFirst().split(",",-1)).map(Long::valueOf).toList();
            int processed=cycle.runPilot(ids);
            log.info("Пилот: передано в обработку {}",processed);
            System.exit(0);
        }
        if (args.containsOption("pilot-video-preview")) {
            var values=args.getOptionValues("pilot-video-preview");
            if (values==null || values.size()!=1) throw new IllegalArgumentException("Нужен один ID");
            log.info("Видеопилот: доставлено={}",cycle.sendPilotVideoPreview(Long.parseLong(values.getFirst())));
            return;
        }
        if (runtime.pilot()) return;

        if (args.containsOption("bootstrap-own")) {
            bootstrapOwn();
            System.exit(0);
        }
        if (args.containsOption("ingest")) {
            ingest.ingest();
            System.exit(0);
        }
        if (args.containsOption("run-once")) {
            cycle.runCycle(true);
            System.exit(0);
        }
        // иначе — обычный серверный режим
    }

    /** Bot API не отдаёт старую историю канала — заполняем own_posts парсингом t.me/s */
    private void bootstrapOwn() {
        log.info("Bootstrap: читаю историю канала @{}", props.channelUsername());
        List<SourceItem> items = tg.readChannel(props.channelUsername(), "own", "ru", 12);
        int added = 0;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (SourceItem it : items) {
            try {
                long msgId = Long.parseLong(it.externalId());
                if (ownRepo.existsByMessageId(msgId)) {
                    continue;
                }
                String hash = HashUtil.sha256(it.title() + "\n" + it.text());
                OwnPost op = new OwnPost();
                op.setMessageId(msgId);
                op.setTitle(it.title().length() > 1000 ? it.title().substring(0, 1000) : it.title());
                op.setText(it.text().length() > 4500 ? it.text().substring(0, 4500) : it.text());
                op.setUrl(it.url());
                op.setPublishedAt(it.publishedAt());
                op.setHash(hash);
                op.setCreatedAt(now);
                if (embeddings.enabled()) {
                    float[] v = embeddings.embed(it.title() + " " + it.text());
                    if (v != null) {
                        op.setEmbedding(EmbedUtil.toBytes(v));
                    }
                }
                ownRepo.save(op);
                seenRepo.save(new SeenHash(hash, now));
                added++;
            } catch (Exception e) {
                log.debug("Пропущен пост {}: {}", it.externalId(), e.getMessage());
            }
        }
        log.info("Bootstrap завершён: добавлено {} постов из {} прочитанных", added, items.size());
    }
}

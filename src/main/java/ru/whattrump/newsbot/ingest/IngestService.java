package ru.whattrump.newsbot.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.source.RssSourceReader;
import ru.whattrump.newsbot.source.SourceItem;
import ru.whattrump.newsbot.source.TelegramSourceReader;
import ru.whattrump.newsbot.store.EmbedUtil;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;
import ru.whattrump.newsbot.store.SeenHash;
import ru.whattrump.newsbot.store.SeenHashRepository;
import ru.whattrump.newsbot.util.HashUtil;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** Сбор из всех источников → фильтр войны/рекламы → дедуп по хэшу → запись в БД */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    public record IngestStats(int added, int blockedWar, int dupHash) {}

    private final AppProperties props;
    private final RssSourceReader rss;
    private final TelegramSourceReader tg;
    private final TopicFilter topicFilter;
    private final NewsRepository newsRepo;
    private final SeenHashRepository seenRepo;
    private final ru.whattrump.newsbot.llm.EmbeddingClient embeddings;
    private final RuntimeSettings runtime;

    public IngestService(AppProperties props, RssSourceReader rss, TelegramSourceReader tg,
                         TopicFilter topicFilter, NewsRepository newsRepo, SeenHashRepository seenRepo,
                         ru.whattrump.newsbot.llm.EmbeddingClient embeddings, RuntimeSettings runtime) {
        this.props = props;
        this.rss = rss;
        this.tg = tg;
        this.topicFilter = topicFilter;
        this.newsRepo = newsRepo;
        this.seenRepo = seenRepo;
        this.embeddings = embeddings;
        this.runtime = runtime;
    }

    public IngestStats ingest() {
        int added = 0, blocked = 0, dup = 0;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<String> disabled = runtime.disabledSources();
        for (AppProperties.Source src : props.sources()) {
            if (disabled.contains(src.name())) {
                log.info("Источник «{}» отключён в панели — пропускаю", src.name());
                continue;
            }
            List<SourceItem> items = "telegram".equalsIgnoreCase(src.type())
                    ? tg.read(src)
                    : rss.read(src);
            int srcAdded = 0;
            for (SourceItem it : items) {
                try {
                    if (topicFilter.isBlocked(it.title(), it.text())) {
                        blocked++;
                        continue;
                    }
                    String hash = HashUtil.sha256(it.title() + "\n" + it.text());
                    if (seenRepo.existsById(hash) || newsRepo.findByUrl(it.url()).isPresent()) {
                        dup++;
                        continue;
                    }
                    News n = new News();
                    n.setSource(src.name());
                    n.setTitle(truncate(it.title(), 1000));
                    n.setText(truncate(it.text(), 19000));
                    n.setUrl(it.url());
                    n.setImageUrl(it.imageUrl());
                    n.setPublishedAt(it.publishedAt());
                    n.setHash(hash);
                    n.setStatus("new");
                    n.setCreatedAt(now);
                    if (embeddings.enabled()) {
                        float[] v = embeddings.embed(it.title() + " " + it.text());
                        if (v != null) {
                            n.setEmbedding(EmbedUtil.toBytes(v));
                        }
                    }
                    newsRepo.save(n);
                    seenRepo.save(new SeenHash(hash, now));
                    srcAdded++;
                    added++;
                } catch (Exception e) {
                    log.warn("Пропущен материал {}: {}", it.url(), e.getMessage());
                }
            }
            if (!items.isEmpty()) {
                log.info("{} «{}»: получено {}, новых {}", src.type(), src.name(), items.size(), srcAdded);
            }
        }
        log.info("Сбор завершён: новых {}, война-фильтр {}, дублей по хэшу {}", added, blocked, dup);
        return new IngestStats(added, blocked, dup);
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}

package ru.whattrump.newsbot.ingest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.llm.EmbeddingClient;
import ru.whattrump.newsbot.store.EmbedUtil;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;
import ru.whattrump.newsbot.store.OwnPost;
import ru.whattrump.newsbot.store.OwnPostRepository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Смысловой дедуп по эмбеддингам (bge-m3):
 * ≥ dup-threshold → дубль; [gray-low, gray-high) → серая зона,
 * похожие заголовки уйдут в промпт для финальной LLM-сверки.
 * Без эмбеддингов (Ollama выключена) остаётся только хэш-дедуп из IngestService.
 */
@Service
public class DedupService {

    private static final Logger log = LoggerFactory.getLogger(DedupService.class);

    public record Candidate(News news, List<String> similarTitles) {}

    private final AppProperties props;
    private final NewsRepository newsRepo;
    private final OwnPostRepository ownRepo;
    private final EmbeddingClient embeddings;

    public DedupService(AppProperties props, NewsRepository newsRepo,
                        OwnPostRepository ownRepo, EmbeddingClient embeddings) {
        this.props = props;
        this.newsRepo = newsRepo;
        this.ownRepo = ownRepo;
        this.embeddings = embeddings;
    }

    public List<Candidate> filter(List<News> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        LocalDateTime after = LocalDateTime.now(ZoneOffset.UTC).minusDays(props.dedup().windowDays());
        List<OwnPost> own = ownRepo.findByPublishedAtAfterOrderByPublishedAtDesc(after);
        List<News> recent = newsRepo.findByStatusInAndPublishedAtAfterOrderByPublishedAtDesc(
                List.of("new", "sent", "published"), after);

        List<Candidate> ok = new ArrayList<>();
        for (News n : candidates) {
            float[] v = EmbedUtil.toFloats(n.getEmbedding());
            if (v == null) {
                ok.add(new Candidate(n, List.of()));
                continue;
            }
            double best = 0;
            List<Match> similar = new ArrayList<>();
            for (OwnPost o : own) {
                double d = EmbedUtil.cosine(v, EmbedUtil.toFloats(o.getEmbedding()));
                if (d > best) {
                    best = d;
                }
                if (d >= props.dedup().grayLow()) {
                    similar.add(new Match(d, o.getTitle()));
                }
            }
            for (News m : recent) {
                if (m.getId().equals(n.getId())) {
                    continue;
                }
                double d = EmbedUtil.cosine(v, EmbedUtil.toFloats(m.getEmbedding()));
                if (d > best) {
                    best = d;
                }
                if (d >= props.dedup().grayLow()) {
                    similar.add(new Match(d, m.getTitle()));
                }
            }
            if (best >= props.dedup().dupThreshold()) {
                n.setStatus("duplicate");
                newsRepo.save(n);
                log.info("Дубль по смыслу ({}): {}", String.format("%.2f", best), n.getTitle());
                continue;
            }
            similar.sort(Comparator.comparingDouble(Match::d).reversed());
            ok.add(new Candidate(n, similar.stream().limit(5).map(Match::title).toList()));
        }
        return ok;
    }

    private record Match(double d, String title) {}
}

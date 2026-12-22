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

    @org.springframework.beans.factory.annotation.Value("${app.v2.text-dedup:false}")
    private boolean textDedup;

    public List<Candidate> filter(List<News> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        LocalDateTime after = LocalDateTime.now(ZoneOffset.UTC).minusDays(props.dedup().windowDays());
        List<OwnPost> own = ownRepo.findByPublishedAtAfterOrderByPublishedAtDesc(after);
        List<News> recent = newsRepo.findByStatusInAndPublishedAtAfterOrderByPublishedAtDesc(
                List.of("new", "sent", "published"), after);

        if (textDedup) return textCandidates(candidates, own);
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
                if (m.getId().equals(n.getId()) ||
                        ("new".equals(m.getStatus()) && m.getId() > n.getId())) {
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

    static List<Candidate> textCandidates(List<News> candidates, List<OwnPost> own) {
        var seen = new java.util.HashSet<String>();
        var recent = own.stream().filter(p -> p.getTitle()!=null)
                .map(p -> new Title(p.getTitle(), tokens(p.getTitle()))).toList();
        List<Candidate> result = new ArrayList<>();
        for (News news : candidates.stream().sorted(Comparator.comparing(News::getId)).toList()) {
            if (news.getHash()!=null && !news.getHash().isBlank() && !seen.add(news.getHash())) continue;
            var terms = tokens(news.getTitle());
            var similar = recent.stream().filter(t -> !terms.isEmpty() && !t.words().isEmpty())
                    .map(t -> new Match(overlap(terms,t.words()),t.title()))
                    .filter(m -> m.d()>=0.5).sorted(Comparator.comparingDouble(Match::d).reversed())
                    .map(Match::title).distinct().limit(5).toList();
            result.add(new Candidate(news, similar));
        }
        return result;
    }

    private static java.util.Set<String> tokens(String text) {
        if (text==null) return java.util.Set.of();
        return java.util.Arrays.stream(text.toLowerCase(java.util.Locale.ROOT).replace('ё','е')
                .split("[^\\p{L}\\p{N}]+")).filter(t -> !t.isBlank())
                .collect(java.util.stream.Collectors.toSet());
    }

    private static double overlap(java.util.Set<String> a, java.util.Set<String> b) {
        long common = a.stream().filter(b::contains).count();
        return (double) common/(a.size()+b.size()-common);
    }

    private record Title(String title, java.util.Set<String> words) {}

    private record Match(double d, String title) {}
}

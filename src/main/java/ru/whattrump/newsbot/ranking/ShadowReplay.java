package ru.whattrump.newsbot.ranking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.ingest.DedupService.Candidate;
import ru.whattrump.newsbot.llm.StructuredOutput;
import ru.whattrump.newsbot.store.News;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Теневой режим с заранее подготовленными локальными ответами. */
@Component
public class ShadowReplay {
    private static final Logger log = LoggerFactory.getLogger(ShadowReplay.class);
    private final ShadowRanker ranker;
    private final Path directory;
    private final int threshold1;
    private final int threshold2;

    public ShadowReplay(ShadowRanker ranker,
                        @Value("${app.v2.shadow-directory:}") String directory,
                        @Value("${app.v2.shadow-threshold-v1:75}") int threshold1,
                        @Value("${app.v2.shadow-threshold-v2:75}") int threshold2) {
        this.ranker = ranker;
        this.directory = directory.isBlank() ? null : Path.of(directory);
        if (threshold1 < 0 || threshold1 > 100 || threshold2 < 0 || threshold2 > 100)
            throw new IllegalArgumentException("Некорректный порог теневого режима");
        this.threshold1 = threshold1;
        this.threshold2 = threshold2;
    }

    public record Saved(String snapshot, String profile, String prompt, String model, String response) {}

    public static String snapshot(News news) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (String value : new String[]{news.getUrl(), news.getTitle(), news.getText()}) {
                if (value == null) {
                    sha.update((byte) 0);
                } else {
                    sha.update((byte) 1);
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    sha.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                    sha.update(bytes);
                }
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public void observe(List<Candidate> candidates) {
        if (directory == null) return;
        for (Candidate candidate : candidates.stream().limit(12).toList()) {
            try {
                replay(candidate.news());
            } catch (RuntimeException | IOException e) {
                log.warn("Не удалось воспроизвести оценку новости {} ({})",
                        candidate.news().getId(), e.getClass().getSimpleName());
            }
        }
    }

    private void replay(News news) throws IOException {
        Path file = directory.resolve(news.getId() + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
        byte[] bytes;
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(64001);
        }
        if (bytes.length > 64000) throw new IllegalArgumentException("Слишком большой файл");
        var saved = StructuredOutput.decode(new String(bytes, StandardCharsets.UTF_8), Saved.class);
        if (!snapshot(news).equals(saved.snapshot()) || saved.profile().isBlank()
                || saved.prompt().isBlank() || saved.model().isBlank())
            throw new IllegalArgumentException("Неверное происхождение ответа");
        ranker.compare(news.getId(), saved.snapshot(), saved.model(), saved.profile(), saved.prompt(),
                saved.response(), Set.of(), Set.of(), threshold1, threshold2);
    }
}

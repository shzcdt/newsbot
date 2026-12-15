package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.llm.DeepSeekClient;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Мем-видео к посту: LLM придумывает поисковые запросы → yt-dlp ищет на YouTube
 * короткие ролики (3–90 с, от N просмотров) → скачивает mp4 ≤ 45 МБ.
 * Не нашлось — возвращаем empty, пост уйдёт с картинкой или текстом.
 */
@Component
public class VideoFinder {

    private static final Logger log = LoggerFactory.getLogger(VideoFinder.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AppProperties props;
    private final DeepSeekClient llm;

    public VideoFinder(AppProperties props, DeepSeekClient llm) {
        this.props = props;
        this.llm = llm;
    }

    /** @return mp4-файл под пост или empty */
    public Optional<File> findFor(String postTitle) {
        if (!props.video().enabled()) {
            return Optional.empty();
        }
        try {
            for (String query : memeQueries(postTitle)) {
                List<Hit> hits = search(query);
                Optional<File> video = best(hits).flatMap(this::download);
                if (video.isPresent()) {
                    return video;
                }
            }
        } catch (Exception e) {
            log.warn("Поиск видео для «{}»: {}", postTitle, e.getMessage());
        }
        return Optional.empty();
    }

    /** 3 мемных поисковых запроса от LLM; при сбое — один запрос из заголовка */
    List<String> memeQueries(String postTitle) {
        String prompt = """
                Подбери 3 поисковых запроса для поиска КОРОТКОГО ВИДЕОМЕМА (TikTok-стиль) на YouTube \
                под новость ниже. Запросы 2-4 слова: конкретные и визуальные, без абстракций. \
                Можно по-русски и по-английски. Это юмористический канал, ролик должен \
                подсвечивать иронию новости, не пересказывать её.

                Плохо: "politics", "экономика новости"
                Хорошо: "trump funny moment", "bitcoin meme short"

                Новость: %s

                Верни строго JSON: {"queries": ["...", "...", "..."]}
                """.formatted(postTitle == null ? "" : postTitle);
        String out = llm.chat(prompt);
        if (out != null) {
            try {
                int a = out.indexOf('{');
                int b = out.lastIndexOf('}');
                if (a >= 0 && b > a) {
                    JsonNode root = JSON.readTree(out.substring(a, b + 1));
                    List<String> queries = new ArrayList<>();
                    root.path("queries").forEach(q -> {
                        String s = q.asText().strip();
                        if (!s.isBlank()) {
                            queries.add(s);
                        }
                    });
                    if (!queries.isEmpty()) {
                        return queries;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String fallback = postTitle == null ? "funny news meme" : postTitle;
        if (fallback.length() > 60) {
            fallback = fallback.substring(0, 60);
        }
        return List.of(fallback + " meme", "funny news short");
    }

    private record Hit(String id, long durationSec, long views, String url) {}

    /** ytsearch5 по запросу → отфильтрованные хиты */
    List<Hit> search(String query) {
        List<Hit> out = new ArrayList<>();
        try {
            Process p = ytdlp("--skip-download", "--flat-playlist",
                    "--print", "%(id)s|%(duration)s|%(view_count)s|%(webpage_url)s",
                    "ytsearch5:" + query)
                    .redirectErrorStream(true)
                    .start();
            // дренаж в фоне: иначе readAllBytes заблокирует поток до конца процесса
            StringBuilder buf = new StringBuilder();
            Thread drain = new Thread(() -> {
                try {
                    buf.append(new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                } catch (IOException ignored) {
                }
            }, "ytdlp-search-drain");
            drain.setDaemon(true);
            drain.start();
            if (!p.waitFor(90, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.warn("yt-dlp поиск завис (>90 c): {}", query);
                return out;
            }
            drain.join(1000);
            for (String line : buf.toString().lines().toList()) {
                try {
                    String[] parts = line.strip().split("\\|");
                    if (parts.length < 4) {
                        continue;
                    }
                    long dur = parts[1].equals("NA") ? -1 : Long.parseLong(parts[1]);
                    long views = parts[2].equals("NA") || parts[2].equals("None") ? 0 : Long.parseLong(parts[2]);
                    out.add(new Hit(parts[0], dur, views, parts[3]));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            log.debug("yt-dlp поиск «{}»: {}", query, e.getMessage());
        }
        return out;
    }

    private Optional<Hit> best(List<Hit> hits) {
        AppProperties.Video v = props.video();
        return hits.stream()
                .filter(h -> h.durationSec() >= v.minDurationSec() && h.durationSec() <= v.maxDurationSec())
                .filter(h -> h.views() >= v.minViews())
                .max(Comparator.comparingLong(Hit::views));
    }

    /** Скачивание mp4 (лимит размера — лимит Bot API ~50 МБ, держим запас).
     *  Формат: сначала progressive mp4 (видео+звук одним файлом, ffmpeg не нужен);
     *  если yt-dlp скатился в раздельные потоки без слияния — такой файл не берём. */
    Optional<File> download(Hit hit) {
        try {
            Path dir = Path.of(props.video().dir());
            Files.createDirectories(dir);
            String template = dir.resolve("%(id)s.%(ext)s").toString();
            Process p = ytdlp(
                    // progressive mp4 → любой progressive → раздельные потоки (сумма ≤ лимита),
                    // слияние в mp4 делает ffmpeg (tools/ или системный)
                    "-f", "b[ext=mp4][filesize<" + props.video().maxFileMb() + "M]"
                          + "/b[ext=mp4]"
                          + "/bv*[ext=mp4][filesize<" + (props.video().maxFileMb() - 5) + "M]"
                          + "+ba[ext=m4a][filesize<5M]/b",
                    "--merge-output-format", "mp4",
                    "--max-filesize", props.video().maxFileMb() + "M",
                    "--no-playlist", "--newline", "-o", template, hit.url())
                    .redirectErrorStream(true)
                    .start();
            new Thread(() -> {
                try {
                    p.getInputStream().readAllBytes();
                } catch (IOException ignored) {
                }
            }, "ytdlp-drain").start();
            if (!p.waitFor(240, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.warn("yt-dlp скачивание зависло (>240 c): {}", hit.id());
                cleanupLeftovers(dir, hit.id());
                return Optional.empty();
            }
            File f = dir.resolve(hit.id() + ".mp4").toFile();
            if (f.isFile() && f.length() > 0) {
                log.info("Видео к посту: {} ({} с, {} просмотров, {} КБ)",
                        hit.id(), hit.durationSec(), hit.views(), f.length() / 1024);
                return Optional.of(f);
            }
            // готового mp4 нет: формат был раздельным и слияние не прошло (нет ffmpeg?)
            log.info("yt-dlp {}: mp4 не собрался (нужен ffmpeg для слияния) — пропускаю", hit.id());
            cleanupLeftovers(dir, hit.id());
        } catch (Exception e) {
            log.warn("yt-dlp скачивание {}: {}", hit.id(), e.getMessage());
        }
        return Optional.empty();
    }

    /** Убираем куски раздельных потоков (ID.fNNN.*), чтобы не копить мусор */
    private void cleanupLeftovers(Path dir, String id) {
        try {
            File[] leftovers = dir.toFile().listFiles((d, name) -> name.startsWith(id + "."));
            if (leftovers != null) {
                for (File lf : leftovers) {
                    if (!lf.delete()) {
                        log.debug("Не удалился {}", lf.getName());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Windows: tools/yt-dlp.exe из проекта; Linux: yt-dlp из PATH (или путь из конфига).
     *  Если рядом лежит ffmpeg (tools/ffmpeg.exe | tools/ffmpeg) — указываем его yt-dlp. */
    private ProcessBuilder ytdlp(String... args) throws IOException {
        String configured = props.video().ytdlpPath();
        String exe;
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        if (configured != null && !configured.isBlank()) {
            exe = configured;
        } else if (new File("tools/yt-dlp.exe").isFile() && windows) {
            exe = "tools/yt-dlp.exe";
        } else {
            exe = "yt-dlp";
        }
        String ffmpeg = windows
                ? (new File("tools/ffmpeg.exe").isFile() ? "tools/ffmpeg.exe" : null)
                : (new File("tools/ffmpeg").canExecute() ? "tools/ffmpeg" : null);
        int extra = ffmpeg == null ? 0 : 2;
        String[] cmd = new String[args.length + 1 + extra];
        cmd[0] = exe;
        System.arraycopy(args, 0, cmd, 1, args.length);
        if (ffmpeg != null) {
            cmd[cmd.length - 2] = "--ffmpeg-location";
            cmd[cmd.length - 1] = ffmpeg;
        }
        return new ProcessBuilder(cmd);
    }
}

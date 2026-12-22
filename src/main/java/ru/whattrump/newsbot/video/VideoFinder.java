package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;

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

    public VideoFinder(AppProperties props) {
        this.props = props;
    }

    record Hit(String id, long durationSec, long views, String url, String title) {}

    /** ytsearch5 по запросу → отфильтрованные хиты */
    List<Hit> search(String query) {
        List<Hit> out = new ArrayList<>();
        try {
            Process p = ytdlp("--skip-download", "--flat-playlist",
                    "--print", "%(id)s|%(duration)s|%(view_count)s|%(webpage_url)s|%(title)s",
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
                    String[] parts = line.strip().split("\\|", 5);
                    if (parts.length < 4 || !parts[0].matches("[A-Za-z0-9_-]{11}")) {
                        continue;
                    }
                    long dur = parts[1].equals("NA") ? -1 : Long.parseLong(parts[1]);
                    long views = parts[2].equals("NA") || parts[2].equals("None") ? 0 : Long.parseLong(parts[2]);
                    out.add(new Hit(parts[0], dur, views, "https://www.youtube.com/watch?v=" + parts[0], parts.length==5 ? parts[4] : ""));
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            log.debug("yt-dlp поиск «{}»: {}", query, e.getMessage());
        }
        return out;
    }

    /** Download a specifically selected YouTube ID when the owner has enabled the licensed fallback. */
    public Path downloadById(String id) {
        if (id==null || !id.matches("[A-Za-z0-9_-]{11}")) return null;
        Path file=null;
        try {
            Path dir=Path.of(props.video().dir());
            Files.createDirectories(dir);
            file=Files.createTempFile(dir,"youtube-", ".mp4");
            Files.deleteIfExists(file);
            Process process=ytdlp("--no-playlist","--no-part","--no-cache-dir","--retries","0",
                    "--max-filesize",props.video().maxFileMb()+"M","-f",
                    "b[ext=mp4][filesize<"+props.video().maxFileMb()+"M]/b[ext=mp4]",
                    "--merge-output-format","mp4","-o",file.toString(),
                    "https://www.youtube.com/watch?v="+id).redirectErrorStream(true).start();
            Thread drain=new Thread(()->{try { process.getInputStream().readAllBytes(); } catch(IOException ignored) { }});
            drain.setDaemon(true);
            drain.start();
            if (!process.waitFor(90,TimeUnit.SECONDS)) {
                process.destroyForcibly();
                Files.deleteIfExists(file);
                return null;
            }
            drain.join(1000);
            if (process.exitValue()==0 && Files.isRegularFile(file) && Files.size(file)>0) return file;
            Files.deleteIfExists(file);
            return null;
        } catch (Exception unavailable) {
            if (file!=null) try { Files.deleteIfExists(file); } catch (IOException ignored) { }
            log.debug("Разрешённое скачивание YouTube недоступно: {}",unavailable.getClass().getSimpleName());
            return null;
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

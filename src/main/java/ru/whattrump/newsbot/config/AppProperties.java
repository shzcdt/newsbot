package ru.whattrump.newsbot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

/**
 * Все настройки бота — из application.yml (prefix "app").
 * Правятся без кода.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String timezone,
        String channelUsername,
        long editorChatId,
        String publishMode,
        String cycleCron,
        String ingestCron,
        String digestCron,
        String backupCron,
        Window window,
        List<Source> sources,
        Dedup dedup,
        List<String> warKeywords,
        List<String> adKeywords,
        String passport,
        Backup backup,
        int alertMinIntervalMinutes,
        Video video,
        int digestTopN
) {

    public record Window(Set<DayOfWeek> days, LocalTime start, LocalTime end, int postsPerCycle) {}

    public record Source(String type, String name, String url, String lang, double weight) {}

    public record Dedup(boolean embeddings, double dupThreshold, double grayLow, double grayHigh, int windowDays) {}

    public record Backup(String dir, int keep) {}

    /** Мем-видео к посту (yt-dlp / YouTube). ytdlpPath пуст = автодетект (tools/yt-dlp.exe | yt-dlp) */
    public record Video(boolean enabled, int minDurationSec, int maxDurationSec,
                        long minViews, int maxFileMb, String dir, String ytdlpPath) {}

    /** Рабочее окно: день входит в список И время в диапазоне [start, end) */
    public boolean inWindow(ZonedDateTime now) {
        if (window == null || window.days() == null) {
            return false;
        }
        LocalTime t = now.toLocalTime();
        return window.days().contains(now.getDayOfWeek())
                && !t.isBefore(window.start())
                && t.isBefore(window.end());
    }

    /** Вес источника при ранжировании (по имени из конфига) */
    public double weightOf(String sourceName) {
        if (sources == null) {
            return 1.0;
        }
        return sources.stream()
                .filter(s -> s.name() != null && s.name().equals(sourceName))
                .findFirst()
                .map(Source::weight)
                .orElse(1.0);
    }
}

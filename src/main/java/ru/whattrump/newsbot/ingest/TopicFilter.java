package ru.whattrump.newsbot.ingest;

import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;

import java.util.List;
import java.util.Locale;

/**
 * Стоп-фильтр тем. Железные правила проекта:
 *  - новости о войне не проходят НИКОГДА (app.war-keywords);
 *  - реклама и мусор доноров не проходят тоже (app.ad-keywords:
 *    erid, #реклама, промокоды, «партнёрский материал»).
 * Списки задаются в application.yml, расширяются без кода.
 */
@Component
public class TopicFilter {

    private final List<String> warKeywords;
    private final List<String> adKeywords;

    public TopicFilter(AppProperties props) {
        this.warKeywords = lower(props.warKeywords());
        this.adKeywords = lower(props.adKeywords());
    }

    private static List<String> lower(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(k -> k.toLowerCase(Locale.ROOT).strip())
                .toList();
    }

    /** true = материал выбрасывается молча, до LLM он не дойдёт */
    public boolean isBlocked(String title, String text) {
        String s = ((title == null ? "" : title) + " " + (text == null ? "" : text))
                .toLowerCase(Locale.ROOT);
        for (String k : warKeywords) {
            if (s.contains(k)) {
                return true;
            }
        }
        for (String k : adKeywords) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Только для диагностики/тестов: за что именно выброшено ("war" / "ad") или null */
    public String reason(String title, String text) {
        String s = ((title == null ? "" : title) + " " + (text == null ? "" : text))
                .toLowerCase(Locale.ROOT);
        for (String k : warKeywords) {
            if (s.contains(k)) {
                return "war";
            }
        }
        for (String k : adKeywords) {
            if (s.contains(k)) {
                return "ad";
            }
        }
        return null;
    }
}

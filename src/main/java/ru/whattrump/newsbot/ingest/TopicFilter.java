package ru.whattrump.newsbot.ingest;

import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;

import java.util.List;
import java.util.Locale;

/**
 * Стоп-фильтр тем. Железное правило проекта: новости о войне не проходят НИКОГДА.
 * Слова задаются в application.yml (app.war-keywords), можно расширять без кода.
 */
@Component
public class TopicFilter {

    private final List<String> keywords;

    public TopicFilter(AppProperties props) {
        this.keywords = props.warKeywords() == null ? List.of()
                : props.warKeywords().stream()
                        .filter(k -> k != null && !k.isBlank())
                        .map(k -> k.toLowerCase(Locale.ROOT).strip())
                        .toList();
    }

    /** true = материал выбрасывается молча, до LLM он не дойдёт */
    public boolean isBlocked(String title, String text) {
        if (keywords.isEmpty()) {
            return false;
        }
        String s = ((title == null ? "" : title) + " " + (text == null ? "" : text))
                .toLowerCase(Locale.ROOT);
        for (String k : keywords) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }
}

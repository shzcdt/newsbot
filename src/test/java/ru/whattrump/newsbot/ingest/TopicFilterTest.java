package ru.whattrump.newsbot.ingest;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.config.AppProperties;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicFilterTest {

    private TopicFilter filter(List<String> keywords) {
        AppProperties props = new AppProperties(null, null, 0, null, null, null, null,
                new AppProperties.Window(Set.of(DayOfWeek.MONDAY), LocalTime.NOON, LocalTime.MIDNIGHT, 3),
                List.of(), null, keywords, null, null, 0);
        return new TopicFilter(props);
    }

    @Test
    void blocksWarNews() {
        assertTrue(filter(List.of("ракет", "войн"))
                .isBlocked("Россия нанесла ракетный удар по объектам", "Подробности не приводятся"));
    }

    @Test
    void normalNewsPasses() {
        assertFalse(filter(List.of("войн", "ракет"))
                .isBlocked("ЦБ снизил ставку до 12%", "Решение ожидаемое"));
    }

    @Test
    void catchesAnyWordForm() {
        assertTrue(filter(List.of("войн")).isBlocked("Экономические последствия войны", ""));
    }

    @Test
    void commonWordWithPrefixIsSafe() {
        // «сво» убрали из списка: оно ловило бы «своих», «свою»
        assertFalse(filter(List.of("войн")).isBlocked("Компания продала своих активов", "текст"));
    }

    @Test
    void emptyKeywordsBlockNothing() {
        assertFalse(filter(List.of()).isBlocked("Любая новость", "текст"));
    }
}

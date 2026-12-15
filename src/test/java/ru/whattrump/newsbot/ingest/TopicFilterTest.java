package ru.whattrump.newsbot.ingest;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.config.AppProperties;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicFilterTest {

    private TopicFilter filter(List<String> keywords) {
        return filter(keywords, List.of());
    }

    private TopicFilter filter(List<String> warKeywords, List<String> adKeywords) {
        AppProperties props = new AppProperties(null, null, 0, null, null, null, null, null,
                new AppProperties.Window(Set.of(DayOfWeek.MONDAY), LocalTime.NOON, LocalTime.MIDNIGHT, 3),
                List.of(), null, warKeywords, adKeywords, null, null, 0, null, 0);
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

    @Test
    void blocksAdsByErid() {
        // erid — обязательная пометка рекламы; посты с ней — мусор донора
        assertTrue(filter(List.of(), List.of("erid", "#реклам"))
                .isBlocked("Лучшие вклады осени", "Ищете, куда положить деньги? erid=2SDnjcL"));
    }

    @Test
    void blocksPartnerMaterial() {
        assertTrue(filter(List.of(), List.of("партнёрский материал"))
                .isBlocked("Партнёрский материал", "Как открыть ИП за один день"));
    }

    @Test
    void cleanSponsorFreeNewsPassesAdFilter() {
        assertFalse(filter(List.of(), List.of("erid", "#реклам", "промокод"))
                .isBlocked("ЦБ отозвал лицензию у банка", "Крупный банк лишился лицензии"));
    }

    @Test
    void reasonSeparatesWarAndAds() {
        TopicFilter f = filter(List.of("войн"), List.of("erid"));
        assertEquals("war", f.reason("Последствия войны для экономики", ""));
        assertEquals("ad", f.reason("Вклад под 20%", "промокод erid"));
        assertEquals(null, f.reason("Обычная новость", ""));
    }
}

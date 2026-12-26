package ru.whattrump.newsbot.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactValidatorTest {

    private final FactValidator v = new FactValidator();

    @Test
    void keepsAllNumbers() {
        assertTrue(v.isValid("ЦБ сохранил ставку 17%", "Решение принято 12 сентября",
                "Центробанк оставил ключевую ставку 17%, решение объявлено 12 сентября"));
    }

    @Test
    void rejectsLostNumber() {
        assertFalse(v.isValid("Инфляция составила 8,3%", "Ожидали 8,5%",
                "Инфляция замедлилась, говорят аналитики"));
    }

    @Test
    void wordBoundaryProtectsFromSubstring() {
        // «20» не должно считаться найденным внутри «2020»
        assertFalse(v.isValid("Курс вырос на 20 пунктов", "детали",
                "Вспоминаем 2020 год: тогда всё было иначе"));
    }

    @Test
    void commaAndDotAreEquivalent() {
        assertTrue(v.isValid("Инфляция 8,3% за год", "", "Годовая инфляция — 8.3%"));
    }

    @Test
    void structuredPostSeparatesCommentary() {
        var item = new ru.whattrump.newsbot.store.News();
        item.setTitle("Ставка 12%");
        item.setText("Решение ЦБ");
        String body = """
                {"lead":"Ставка 12%","details":[],"attribution":"Решение ЦБ","irony":"Комментарий"}
                """;
        var post = RewriteService.format(item,body);
        assertFalse(post.text().contains("Комментарий"));
        assertTrue(post.evidence().contains("Решение ЦБ"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> RewriteService.format(item,body.replace("12%","18%")));
        assertFalse(v.grounded("Текст 15", "Текст 15 45"));
    }
}

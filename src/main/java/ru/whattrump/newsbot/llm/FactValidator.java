package ru.whattrump.newsbot.llm;

import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Валидатор фактов: все числа и даты из источника обязаны остаться в рерайте.
 * Ловит главный класс ошибок LLM — потерю/искажение цифр. Не сошлось → пост не уходит.
 */
@Component
public class FactValidator {

    private static final Pattern NUM = Pattern.compile("\\d+(?:[.,:]\\d+)*");

    public boolean isValid(String sourceTitle, String sourceText, String post) {
        String src = normalize(sourceTitle) + " " + normalize(sourceText);
        String out = normalize(post);
        Set<String> missing = new LinkedHashSet<>();
        Matcher m = NUM.matcher(src);
        while (m.find()) {
            String token = m.group();
            if (token.replaceAll("[^0-9]", "").matches("0+")) {
                continue; // "0", "00" — не факт
            }
            if (!contains(out, token) && !contains(out, token.replace(',', '.'))) {
                missing.add(token);
            }
        }
        return missing.isEmpty();
    }

    /** Строгий путь для структурированного рерайта. */
    public boolean grounded(String source, String post) {
        if (source == null || post == null || post.isBlank()) return false;
        return numbers(source).equals(numbers(post));
    }

    private Set<String> numbers(String text) {
        Set<String> values = new LinkedHashSet<>();
        Matcher matcher = NUM.matcher(text);
        while (matcher.find()) values.add(matcher.group().replace(',', '.'));
        return values;
    }

    private boolean contains(String out, String token) {
        Pattern p = Pattern.compile("(?<!\\d)" + Pattern.quote(token) + "(?!\\d)");
        return p.matcher(out).find();
    }

    private String normalize(String s) {
        return (s == null ? "" : s)
                .replace('\u00A0', ' ')
                .replace('\u2009', ' ')
                .toLowerCase()
                .replaceAll("\\s+", "");
    }
}

package ru.whattrump.newsbot.store;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Даты — как ISO-строки в SQLite: диалект Hibernate пишет epoch-миллисекунды,
 * которые потом не читаются. ISO-строки ещё и сортируются правильно.
 * Применяется ко всем полям LocalDateTime автоматически.
 */
@Converter(autoApply = true)
public class LocalDateTimeConverter implements AttributeConverter<LocalDateTime, String> {

    private static final DateTimeFormatter F = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    @Override
    public String convertToDatabaseColumn(LocalDateTime value) {
        return value == null ? null : value.format(F);
    }

    @Override
    public LocalDateTime convertToEntityAttribute(String s) {
        return s == null || s.isBlank() ? null : LocalDateTime.parse(s.length()>10 && s.charAt(10)==' '
                ? s.substring(0,10)+'T'+s.substring(11) : s,F);
    }
}

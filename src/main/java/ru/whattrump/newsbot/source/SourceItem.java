package ru.whattrump.newsbot.source;

import java.time.LocalDateTime;

/**
 * Один свежий материал из любого источника.
 * publishedAt — в UTC.
 */
public record SourceItem(
        String type,
        String sourceName,
        String lang,
        String externalId,
        String title,
        String text,
        String url,
        String imageUrl,
        LocalDateTime publishedAt
) {}

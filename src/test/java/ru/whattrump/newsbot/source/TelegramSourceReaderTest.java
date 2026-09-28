package ru.whattrump.newsbot.source;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TelegramSourceReaderTest {

    @Test
    void parsesMessagesTextAndPhoto() throws Exception {
        String html = Files.readString(Path.of("src/test/resources/tme-sample.html"));
        Document doc = Jsoup.parse(html);
        TelegramSourceReader reader = new TelegramSourceReader();

        List<SourceItem> items = reader.parse(doc, "rian_ru", "РИА", "ru");

        assertEquals(2, items.size());

        SourceItem first = items.get(0);
        assertEquals("171418", first.externalId());
        assertEquals("ЦБ сохранил ставку на уровне 17%.", first.title());
        assertEquals("https://t.me/rian_ru/171418", first.url());
        assertEquals(2026, first.publishedAt().getYear());
        assertEquals("telegram", first.type());

        SourceItem second = items.get(1);
        assertEquals("https://cdn4.telesco.pe/file/photo.jpg", second.imageUrl());
        assertEquals("Курс евро опустился ниже 100 рублей впервые за месяц.", second.title());
    }
}

package ru.whattrump.newsbot.source;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.config.BotProxy;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Читает публичные Telegram-каналы через веб-превью t.me/s/<username>.
 * Тот же механизм, что у RSSHub, но без контейнера.
 */
@Component
public class TelegramSourceReader {

    private static final Logger log = LoggerFactory.getLogger(TelegramSourceReader.class);
    private static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";
    private static final Pattern BG_URL = Pattern.compile("url\\('([^']+)'");

    public List<SourceItem> read(AppProperties.Source src) {
        return readChannel(src.url(), src.name(), src.lang(), 1);
    }

    /** Последние страницы канала (для --bootstrap-own своего канала) */
    public List<SourceItem> readChannel(String username, String name, String lang, int pages) {
        List<SourceItem> out = new ArrayList<>();
        String before = "";
        for (int p = 0; p < pages; p++) {
            Document doc = fetchWithRetry("https://t.me/s/" + username + before, username, p + 1);
            if (doc == null) {
                break;
            }
            List<SourceItem> parsed = parse(doc, username, name, lang);
            if (parsed.isEmpty()) {
                break;
            }
            out.addAll(parsed);
            long minId = parsed.stream()
                    .map(SourceItem::externalId)
                    .mapToLong(Long::parseLong)
                    .min().orElse(0);
            before = "?before=" + minId;
        }
        return out;
    }

    /** 3 попытки с паузой — t.me иногда «подтупливает» с первого запроса */
    private Document fetchWithRetry(String url, String username, int page) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                var conn = Jsoup.connect(url)
                        .userAgent(UA)
                        .referrer("https://t.me/")
                        .timeout(20000);
                if (BotProxy.enabled()) {
                    conn.proxy(BotProxy.get());
                }
                return conn.get();
            } catch (Exception e) {
                log.warn("TG «{}» страница {}: попытка {}/3 не удалась: {}",
                        username, page, attempt, e.getMessage());
                if (attempt < 3) {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
            }
        }
        return null;
    }

    /** Разбор одной страницы превью (вынесен для юнит-тестов) */
    public List<SourceItem> parse(Document doc, String username, String name, String lang) {
        List<SourceItem> out = new ArrayList<>();
        for (Element msg : doc.select("div.tgme_widget_message[data-post]")) {
            if (msg.hasClass("tgme_widget_message_service")) {
                continue;
            }
            try {
                String[] parts = msg.attr("data-post").split("/");
                long id = Long.parseLong(parts[parts.length - 1]);
                Element textEl = msg.selectFirst("div.tgme_widget_message_text");
                String text = textEl == null ? "" : textEl.wholeText().strip();
                if (text.isBlank()) {
                    continue; // посты без текста (голые картинки) не для новостей
                }
                LocalDateTime pub = LocalDateTime.now(ZoneOffset.UTC);
                Element timeEl = msg.selectFirst("time[datetime]");
                if (timeEl != null) {
                    pub = OffsetDateTime.parse(timeEl.attr("datetime"))
                            .toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime();
                }
                String image = extractImage(msg);
                out.add(new SourceItem("telegram", name != null ? name : username,
                        lang != null ? lang : "ru", String.valueOf(id), titleOf(text), text,
                        "https://t.me/" + username + "/" + id, image, pub));
            } catch (Exception e) {
                log.debug("Пропущен пост {}: {}", msg.attr("data-post"), e.getMessage());
            }
        }
        return out;
    }

    /** Фото поста или обложка видео (объект Telegram хранит их как background-image) */
    private String extractImage(Element msg) {
        for (String sel : new String[]{
                ".tgme_widget_message_photo_wrap",
                ".tgme_widget_message_video_wrap i[style]"}) {
            Element el = msg.selectFirst(sel);
            if (el != null) {
                Matcher m = BG_URL.matcher(el.attr("style"));
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        return null;
    }

    private String titleOf(String text) {
        int nl = text.indexOf('\n');
        String first = nl > 0 ? text.substring(0, nl) : text;
        return first.length() > 140 ? first.substring(0, 140) : first;
    }
}

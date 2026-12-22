package ru.whattrump.newsbot.source;

import com.rometools.rome.feed.synd.SyndEnclosure;
import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.whattrump.newsbot.config.AppProperties;

import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** RSS/Atom через ROME */
@Component
public class RssSourceReader {

    private static final Logger log = LoggerFactory.getLogger(RssSourceReader.class);

    public List<SourceItem> read(AppProperties.Source src) {
        List<SourceItem> out = new ArrayList<>();
        try {
            SyndFeed feed = new SyndFeedInput().build(new XmlReader(URI.create(src.url()).toURL()));
            for (SyndEntry e : feed.getEntries()) {
                String title = clean(e.getTitle());
                String text = clean(e.getDescription() != null ? e.getDescription().getValue()
                        : (!e.getContents().isEmpty() ? e.getContents().get(0).getValue() : ""));
                if (title.isBlank() && text.isBlank()) {
                    continue;
                }
                Date date = e.getPublishedDate() != null ? e.getPublishedDate() : new Date();
                LocalDateTime pub = date.toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime();
                String img = e.getEnclosures().stream()
                        .filter(en -> en.getType() != null && en.getType().startsWith("image"))
                        .map(SyndEnclosure::getUrl)
                        .findFirst().orElse(null);
                String link = e.getLink() != null ? e.getLink() : e.getUri();
                out.add(new SourceItem("rss", src.name(), src.lang(), link, title, text, link, img, pub));
            }
        } catch (Exception e) {
            log.warn("RSS «{}» ({}) не прочитан: {}", src.name(), src.url(), e.getMessage());
        }
        return out;
    }

    private String clean(String s) {
        return s == null ? "" : Jsoup.parse(s).text().strip();
    }
}

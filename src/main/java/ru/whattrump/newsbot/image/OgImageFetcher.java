package ru.whattrump.newsbot.image;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;

/** Картинка новости: og:image из источника. Нет — пост без фото */
@Component
public class OgImageFetcher {

    private static final Logger log = LoggerFactory.getLogger(OgImageFetcher.class);
    private static final String UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";

    public String fetch(String pageUrl) {
        if (pageUrl == null || pageUrl.isBlank()) {
            return null;
        }
        try {
            Document doc = Jsoup.connect(pageUrl)
                    .userAgent(UA)
                    .referrer("https://www.google.com/")
                    .timeout(10000)
                    .followRedirects(true)
                    .get();
            Element meta = doc.selectFirst(
                    "meta[property=og:image], meta[name=og:image], meta[property=og:image:secure_url]");
            if (meta == null) {
                return null;
            }
            String content = meta.attr("content");
            if (content.isBlank()) {
                return null;
            }
            return URI.create(pageUrl).resolve(content).toString();
        } catch (Exception e) {
            log.debug("og:image {}: {}", pageUrl, e.getMessage());
            return null;
        }
    }
}

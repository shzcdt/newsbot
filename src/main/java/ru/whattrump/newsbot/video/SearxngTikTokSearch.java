package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

final class SearxngTikTokSearch {
    private static final Pattern PATH = Pattern.compile("/@[A-Za-z0-9_.]{1,32}/video/([0-9]{5,24})");
    private final MetadataHttp http;
    private final URI endpoint;

    SearxngTikTokSearch(String base) {
        this(base, new MetadataHttp(HttpClient.newBuilder().proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(3)).build()));
    }

    SearxngTikTokSearch(String base, MetadataHttp http) {
        this.endpoint = URI.create(base);
        if (!"http".equals(endpoint.getScheme()) || endpoint.getHost() == null ||
                endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null ||
                !List.of("", "/").contains(endpoint.getPath()))
            throw new IllegalArgumentException("Для SearXNG нужен адрес приватного HTTP-сервиса");
        this.http = http;
    }

    record Batch(int attempts, List<VideoProvider.Clip> clips) {}

    Batch searchBatch(List<String> phrases, String engine) {
        boolean bing = "bing videos".equals(engine);
        var selected = new LinkedHashMap<String, VideoProvider.Clip>();
        int attempts = 0;
        var queries = phrases.stream().map(phrase -> bing ? webPhrase(phrase) : phrase)
                .filter(phrase -> !phrase.isBlank()).distinct().limit(bing ? 3 : 1).toList();
        for (String phrase : queries) {
            attempts++;
            try {
                for (var clip : search(phrase, engine).stream().limit(bing && queries.size() > 1 ? 4 : 10).toList()) {
                    selected.putIfAbsent(clip.id(), clip);
                    if (selected.size() == 10) return new Batch(attempts, List.copyOf(selected.values()));
                }
            } catch (IllegalStateException unavailable) {
                if (selected.isEmpty()) throw unavailable;
                break;
            }
        }
        return new Batch(attempts, List.copyOf(selected.values()));
    }

    static String webPhrase(String phrase) {
        return phrase.replaceAll("(?iu)(?:^|\\s)(?:русск(?:ий|ая)\\s+(?:скетч|реакция)|юмор\\s+на\\s+русском)(?=\\s|$)",
                " прикол").strip();
    }

    List<VideoProvider.Clip> search(String phrase, String engine) {
        if (!List.of("duckduckgo", "bing videos", "startpage").contains(engine))
            throw new IllegalStateException("Движок SearXNG не разрешён в пилоте");
        String query = URLEncoder.encode("site:tiktok.com " + phrase, StandardCharsets.UTF_8);
        var response = http.request(endpoint.resolve("/search") + "?q=" + query
                + "&format=json&language=ru-RU&engines=" + URLEncoder.encode(engine, StandardCharsets.UTF_8),
                null, null, null);
        var clips = parse(response);
        if (clips.isEmpty() && !response.path("unresponsive_engines").isEmpty())
            throw new IllegalStateException("Движок SearXNG недоступен");
        return clips;
    }

    static List<VideoProvider.Clip> parse(JsonNode response) {
        var clips = new LinkedHashMap<String, VideoProvider.Clip>();
        var results = response.path("results");
        if (!results.isArray()) throw new IllegalStateException("Неверный ответ SearXNG");
        for (var row : results) {
            URI uri;
            try {
                uri = URI.create(row.path("url").asText());
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            if (!"https".equals(uri.getScheme()) || uri.getRawAuthority() == null ||
                    !List.of("tiktok.com", "www.tiktok.com").contains(uri.getRawAuthority())) continue;
            var match = PATH.matcher(uri.getRawPath());
            if (!match.matches()) continue;
            String id = match.group(1);
            String title = row.path("title").asText().strip();
            String caption = "https://www.tiktok.com" + uri.getRawPath()
                    + " | caption=" + title.substring(0, Math.min(title.length(), 180));
            // Duration and playback are checked by TikTokIndexProvider.inspect.
            clips.putIfAbsent(id, new VideoProvider.Clip(id, caption, 0, null, null, null, null));
            if (clips.size() == 10) break;
        }
        return List.copyOf(clips.values());
    }
}

package ru.whattrump.newsbot.video;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

record YouTubeDataProvider(MetadataHttp http,String key) implements VideoProvider {
    public Source source() { return Source.YOUTUBE; }

    public List<Clip> search(String phrase) {
        if (key==null || key.isBlank()) throw new IllegalStateException("Нет ключа YouTube");
        String base="https://www.googleapis.com/youtube/v3/";
        var matches=http.request(base+"search?part=snippet&type=video&maxResults=10&q="+
                URLEncoder.encode(phrase,StandardCharsets.UTF_8),"X-Goog-Api-Key",key,null);
        Set<String> ids=new LinkedHashSet<>();
        for (var item:matches.path("items")) {
            String id=item.path("id").path("videoId").asText("");
            if (id.matches("[A-Za-z0-9_-]{11}") && ids.size()<10) ids.add(id);
        }
        if (ids.isEmpty()) return List.of();
        var details=http.request(base+"videos?part=snippet,contentDetails,statistics&id="+
                String.join(",",ids),"X-Goog-Api-Key",key,null);
        List<Clip> clips=new ArrayList<>();
        for (var item:details.path("items")) {
            String id=item.path("id").asText("");
            if (!ids.remove(id)) continue;
            try {
                var duration=Duration.parse(item.path("contentDetails").path("duration").asText());
                if (duration.compareTo(Duration.ofSeconds(3))<0 ||
                        duration.compareTo(Duration.ofSeconds(VideoProvider.MAX_DURATION_SECONDS))>0) continue;
                long seconds=duration.toSeconds()+(duration.getNano()==0?0:1);
                var snippet=item.path("snippet");
                long views=item.path("statistics").path("viewCount").asLong(-1);
                clips.add(new Clip(id,snippet.path("title").asText("")+" "+snippet.path("description").asText(""),
                        (int)seconds,views<0?null:views,null,null,null));
            } catch (java.time.format.DateTimeParseException invalid) {
                // Длительность не подтверждена.
            }
        }
        return clips;
    }
}

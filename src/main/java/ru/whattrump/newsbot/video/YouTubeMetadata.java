package ru.whattrump.newsbot.video;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/** Фабрика должна передать реестр подтверждённых прав. Не загружает файлы. */
public record YouTubeMetadata(VideoFinder finder, Function<String, Instant> rights) implements VideoProvider {
    @Override public Source source() { return Source.YOUTUBE; }

    @Override public List<Clip> search(String phrase) {
        if (phrase.isBlank() || phrase.length()>100) return List.of();
        return finder.search(phrase).stream()
                .filter(hit -> hit.durationSec()>=3 && hit.durationSec()<=VideoProvider.MAX_DURATION_SECONDS)
                .map(hit -> new Clip(hit.id(),caption(hit),(int)hit.durationSec(),hit.views(),
                        null,null,rights.apply(hit.id()))).toList();
    }

    private String caption(VideoFinder.Hit hit) {
        String title = hit.title();
        if (title.isBlank() || "NA".equals(title)) return "";
        return title.strip() + " [YouTube, " + hit.durationSec() + " с]";
    }
}

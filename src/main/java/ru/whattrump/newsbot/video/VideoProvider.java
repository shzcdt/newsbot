package ru.whattrump.newsbot.video;

import java.time.Instant;
import java.util.List;

public interface VideoProvider {
    int MAX_DURATION_SECONDS = 200;
    enum Source { LIBRARY, TIKTOK, YOUTUBE }
    record Clip(String id, String caption, int seconds, Long views, String hash,
                Instant lastUse, Instant rightsUntil) {}
    Source source();
    List<Clip> search(String phrase);
}

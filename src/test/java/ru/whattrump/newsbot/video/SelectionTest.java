package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.ranking.Policies;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static ru.whattrump.newsbot.video.VideoProvider.*;

class SelectionTest {
    private final VideoSelection engine = new VideoSelection(Clock.fixed(Instant.EPOCH,ZoneOffset.UTC));
    private final VideoSelection.Limits limits = new VideoSelection.Limits(6,3,2,12,3,30);
    private final List<String> queries = List.of("one","two","three","four","five","six");

    static class Fake implements VideoProvider {
        int calls;
        Source source;
        List<Clip> result;
        Fake(Source source,Clip... clips) { this.source=source; result=List.of(clips); }
        public Source source() { return source; }
        public List<Clip> search(String phrase) { calls++; return result; }
    }

    Clip clip(String id) { return new Clip(id,"описание",10,0L,id,null,Instant.MAX); }

    VideoSelection.Rating rating(Clip clip) {
        var scores = new HashMap<String,Integer>();
        Policies.VIDEO2.weights().keySet().forEach(k -> scores.put(k,85));
        return new VideoSelection.Rating(.9,scores);
    }

    @Test
    void libraryFirst() {
        var external = new Fake(Source.TIKTOK);
        var library = new Fake(Source.LIBRARY,clip("a"),clip("b"),clip("a"));
        var result=engine.select(List.of(external,library),queries,limits,Policies.VIDEO2,this::rating);
        assertEquals(2,result.size());
        assertEquals(0,external.calls);
    }

    @Test
    void capsCacheAndRejection() {
        var first = new Fake(Source.TIKTOK,new Clip("x","caption",10,null,null,null,null));
        var last = new Fake(Source.YOUTUBE,clip("c"));
        for (int i=0;i<2;i++) {
            assertTrue(engine.select(List.of(first,last),queries,limits,Policies.VIDEO2,
                    c -> new VideoSelection.Rating(.3,rating(c).scores())).isEmpty());
        }
        assertEquals(3,first.calls);
        assertEquals(2,last.calls);
    }

    @Test
    void rejectsLiteral() {
        var parsed=Associations.parse("""
                {"scene":"очередь","emotion":"тревога","contrast":"обещали скорость","kind":"reaction",
                 "ru":["Новый закон","Чиновник в очереди","чиновник в очереди!"],"en":["waiting in line"]}
                ""","Новый закон");
        assertEquals(List.of("чиновник в очереди"),parsed.ru());
    }

    @Test void earlyProviderCannotConsumeTheEntirePool() {
        var tiktok = new Fake(Source.TIKTOK,
                java.util.stream.IntStream.range(0,20).mapToObj(i -> clip("t"+i)).toArray(Clip[]::new));
        var youtube = new Fake(Source.YOUTUBE,clip("approved"));
        var result = engine.select(List.of(tiktok,youtube),queries,limits,Policies.VIDEO2,c ->
                new VideoSelection.Rating(c.id().equals("approved") ? .9 : .2,rating(c).scores()));
        assertEquals(List.of("approved"),result.stream().map(p -> p.clip().id()).toList());
        assertTrue(youtube.calls > 0);
    }

    @Test void newUnapprovedYoutubeMetadataCanBeRankedButNotSelectedForMedia() {
        var unknown = new Fake(Source.YOUTUBE,new Clip("unknown","текстовые метаданные",10,null,null,null,null));
        assertEquals(1,engine.discover(List.of(unknown),queries,limits,Policies.VIDEO2,this::rating).size());
        assertTrue(engine.select(List.of(unknown),queries,limits,Policies.VIDEO2,this::rating).isEmpty());
    }
}

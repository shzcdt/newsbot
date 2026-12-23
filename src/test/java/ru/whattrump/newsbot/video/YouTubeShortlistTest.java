package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class YouTubeShortlistTest {
    private static VideoSelection.Metadata row(String id, String text) {
        return new VideoSelection.Metadata(VideoProvider.Source.YOUTUBE,
                new VideoProvider.Clip(id,text,12,null,null,null,null));
    }

    @Test void scoresWholePageAndDeduplicatesTitles() {
        var rows=new ArrayList<VideoSelection.Metadata>();
        for (int i=0;i<9;i++) rows.add(row("noise"+i,"Инструкция "+i+" новые правила"));
        rows.add(row("winner","Принтер мем\nСбой печати\nAudio metadata: ru"));
        rows.add(row("duplicate","Принтер мем\nAudio metadata: unknown"));
        var result=YouTubeShortlist.select(Map.of("принтер мем",rows),"Акции Xerox");
        assertEquals("winner",result.getFirst().row().clip().id());
        assertFalse(result.stream().anyMatch(x->x.row().clip().id().equals("duplicate")));
    }

    @Test void russianPhraseDoesNotRequireEnglishPair() {
        var idea=new AssociationV41.Idea("реакция","Герой смотрит на сломанный принтер","hypothetical","Офисный абсурд",
                List.of("принтер мем"),List.of("news"),20,75,35,List.of("generic"),"keep");
        var associations=new AssociationV41("Событие","Конфликт","Эмоция","Необычное","Сцена",List.of(idea));
        assertEquals(List.of("принтер мем"),associations.russianQueries("Акции Xerox"));
        assertTrue(associations.queries("Акции Xerox").isEmpty());
    }
}

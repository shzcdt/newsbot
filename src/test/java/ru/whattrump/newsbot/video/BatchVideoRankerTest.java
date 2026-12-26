package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.ranking.Policies;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BatchVideoRankerTest {
    private static final String SCORES = """
            {"association":80,"humor":85,"format":70,"practical":70,"popularity":50}
            """;
    private final List<BatchVideoRanker.Candidate> clips=List.of(
            new BatchVideoRanker.Candidate("x","Комик открывает дверь и видит длинную очередь",10,null));

    String answer(String id,boolean reject,String evidence) {
        return """
                {"items":[{"id":"%s","scores":%s,"confidence":80,"reject":%s,"evidence":"%s"}]}
                """.formatted(id,SCORES,reject,evidence);
    }

    @Test void confidenceFloorIsSpecificToVerifiedTikTokMetadata() {
        assertEquals(.5,VideoSuggestions.confidenceFloor("steadyfetch/"));
        assertEquals(.6,VideoSuggestions.confidenceFloor("tiktok-index/"));
        assertEquals(.6,VideoSuggestions.confidenceFloor(""));
    }

    @Test void evidenceAndEmptyResult() {
        var policy=Policies.VIDEO1;
        assertTrue(BatchVideoRanker.validate(answer("x",false,"очередь"),clips,policy).containsKey("x"));
        assertTrue(BatchVideoRanker.validate(answer("x",true,""),clips,policy).isEmpty());
        assertTrue(BatchVideoRanker.validate(answer("x",false,"нарисованный дракон"),clips,policy).isEmpty());
        assertThrows(IllegalArgumentException.class,()->BatchVideoRanker.validate(answer("wrong",false,"очередь"),clips,policy));
        assertThrows(IllegalArgumentException.class,()->BatchVideoRanker.validate("{\"items\":[]}",clips,policy));
    }
    @Test void searxngFiltersCommercialClipsBeforeCallingFlash() {
        String promo = "Речь: 50 гривен пачка стоит оптом, доставка по городу. | caption=Пакеты от производителя";
        assertTrue(BatchVideoRanker.isCommercial(promo));
        assertTrue(BatchVideoRanker.isCommercial("Речь: Доставка по городу. Стоимость пачки 50 гривен."));
        assertFalse(BatchVideoRanker.isCommercial("Речь: увидел цену и решил подарить открытку."));
        var ranker = new BatchVideoRanker(null,null);
        assertTrue(ranker.rank("searxng/news/1","ярмарка",List.of(
                new BatchVideoRanker.Candidate("x",promo,42,null)),Policies.VIDEO1,null).isEmpty());
    }
}

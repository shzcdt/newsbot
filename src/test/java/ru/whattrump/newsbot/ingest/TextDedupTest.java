package ru.whattrump.newsbot.ingest;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.OwnPost;
import java.util.List;

class TextDedupTest {
    private News news(long id,String title,String hash) {
        var n=new News();
        n.setId(id);
        n.setTitle(title);
        n.setHash(hash);
        return n;
    }

    @Test
    void stableRepresentativeAndUpdates() {
        var post=new OwnPost();
        post.setTitle("Курс вырос на 3 процента");
        var a=news(1,post.getTitle(),"a");
        var b=news(2,post.getTitle(),"a");
        var c=news(3,"Курс вырос на 5 процентов","b");
        var result=DedupService.textCandidates(List.of(b,c,a),List.of(post));
        assertEquals(List.of(a,c),result.stream().map(DedupService.Candidate::news).toList());
        assertEquals(List.of(post.getTitle()),result.getFirst().similarTitles());
    }
}

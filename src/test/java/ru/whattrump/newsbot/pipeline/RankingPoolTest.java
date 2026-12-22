package ru.whattrump.newsbot.pipeline;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.ingest.DedupService;
import ru.whattrump.newsbot.ranking.*;
import ru.whattrump.newsbot.store.News;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RankingPoolTest {
    @Test void bestFromPoolAndShadowKeepsLegacyOrder() {
        var config=new AppProperties("Europe/Moscow","test",7,"admin",null,null,null,null,null,
                List.of(new AppProperties.Source("rss","first","https://example.invalid","en",2),
                        new AppProperties.Source("rss","other","https://example.invalid","ru",1)),
                null,null,null,null,null,0,null,0);
        var mode=new java.util.concurrent.atomic.AtomicReference<>("news-v1");
        var evaluated=new HashSet<Long>();
        var rank=new NewsAssessment(null,null,null,null,null,null,false,0,0) {
            @Override public String mode(){return mode.get();}
            @Override public boolean isRestored(long id){return false;}
            @Override public Outcome evaluate(News item,String config) {
                evaluated.add(item.getId());
                return item.getId()==99?new Outcome("pass",9200):new Outcome("pass",7500);
            }
        };
        var cycle=new CycleService(config,null,null,null,null,null,null,null,null,null,null,null,
                new ShadowReplay(null,"",75,75),null,null,rank);
        var candidates=new ArrayList<DedupService.Candidate>();
        for (long id=1; id<22;id++) candidates.add(candidate(id,"first"));
        candidates.add(candidate(99,"other"));
        assertEquals(99,cycle.order(candidates,1).getFirst().news().getId());
        assertEquals(12,evaluated.size());
        evaluated.clear();
        mode.set("shadow");
        assertEquals("first",cycle.order(candidates,1).getFirst().news().getSource());
        assertTrue(evaluated.contains(99L));
    }

    private DedupService.Candidate candidate(long id,String source) {
        var news=new News();
        news.setId(id);news.setSource(source);news.setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        return new DedupService.Candidate(news,List.of());
    }
}

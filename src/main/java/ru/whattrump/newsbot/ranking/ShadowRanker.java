package ru.whattrump.newsbot.ranking;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.whattrump.newsbot.llm.StructuredOutput;

import java.util.HashMap;
import java.util.Set;

@Service
public class ShadowRanker {
    private final JdbcTemplate db;

    public ShadowRanker(JdbcTemplate db) { this.db = db; }

    /** Сохранённые ответы. Никаких изменений статуса news или внешних запросов. */
    @Transactional
    public void compare(long id, String inputHash, String model, String profile, String prompt,
                        String json, Set<String> allowed, Set<String> tags, int threshold1, int threshold2) {
        if (!Policies.topicGate(allowed,tags)) return;
        var assessment = StructuredOutput.assessment(id,json);
        for (var base : new Policies.Policy[]{Policies.NEWS1,Policies.NEWS2}) {
            int threshold = base==Policies.NEWS1 ? threshold1 : threshold2;
            var policy = new Policies.Policy(base.id(),base.weights(),threshold);
            var scores = new HashMap<>(assessment.scores());
            scores.keySet().retainAll(policy.weights().keySet());
            String route = policy.route(scores);
            if (route.equals("pass") && !"pass".equals(assessment.recommendation())) route="review";
            db.update("""
                    INSERT INTO shadow_assessments(news_id,input_hash,model,profile,prompt,policy,threshold,
                       response,score,route) VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """,id,inputHash,model,profile,prompt,policy.id(),threshold,json,policy.hundredths(scores),route);
        }
    }
}

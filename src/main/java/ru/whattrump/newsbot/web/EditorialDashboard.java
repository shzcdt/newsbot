package ru.whattrump.newsbot.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import ru.whattrump.newsbot.editorial.EditorialStore;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.ranking.NewsAssessment;
import ru.whattrump.newsbot.ranking.Policies;
import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/editorial")
public class EditorialDashboard {
    public record Profile(String version,String body) {}
    public record Activation(String version,String expected) {}
    public record Settings(String newsMode,int v1Threshold,int v2Threshold,boolean pauseAssociations,boolean pauseRanking,String videoFirst) {}
    private final JdbcTemplate db;
    private final EditorialStore editorial;
    private final NewsAssessment assessment;
    private final RuntimeSettings settings;
    private final Map<String,Boolean> integrations;

    public EditorialDashboard(JdbcTemplate db,EditorialStore editorial,RuntimeSettings settings,NewsAssessment assessment,
            @Value("${app.v2.news-assessment:false}") boolean news,
            @Value("${app.v2.associations-preview:false}") boolean association,
            @Value("${app.v2.youtube-metadata:false}") boolean youtube,
            @Value("${app.v2.video-semantic:false}") boolean video,
            @Value("${app.v2.tiktok-enabled:false}") boolean tikTok,
            @Value("${app.v2.apify-limit-microusd:0}") long cap) {
        this.db=db;
        this.editorial=editorial;
        this.settings=settings;
        this.assessment=assessment;
        this.integrations=Map.of("news",news,"associations",association,"youtube",youtube,"semanticVideo",video,"tiktok",tikTok && cap>0 && cap<=100000 && System.getenv("APIFY_TOKEN")!=null);
    }

    @GetMapping("/overview")
    public Map<String,Object> overview() {
        var mode=settings.get("ranker.news.mode");
        return Map.ofEntries(
                Map.entry("settings",new Settings(mode==null?"off":mode,
                        NewsAssessment.threshold(settings,"ranker.news.threshold.v1",75),
                        NewsAssessment.threshold(settings,"ranker.news.threshold.v2",75),
                        "true".equals(settings.get("v2.pause.associations")),
                        "true".equals(settings.get("v2.pause.ranking")),
                        Objects.toString(settings.get("video.first"),"youtube"))),
                Map.entry("integrations",integrations),
                Map.entry("weights",List.of(Policies.NEWS1,Policies.NEWS2,Policies.VIDEO1,Policies.VIDEO2)),
                Map.entry("profiles",db.queryForList("""
                        SELECT p.version,p.available,(p.version=a.version) active
                        FROM editorial_profiles p CROSS JOIN editorial_active a ORDER BY p.available DESC LIMIT 50
                        """)),
                Map.entry("decisions",db.queryForList("""
                        SELECT cluster,kind,asset,reason,at FROM editorial_events
                        ORDER BY at DESC LIMIT 30
                        """)),
                Map.entry("news",db.queryForList("SELECT status,count(*) total FROM news GROUP BY status")),
                Map.entry("queue",db.queryForList("SELECT stage,count(*) total FROM candidate_leases GROUP BY stage")),
                Map.entry("delivery",db.queryForList("""
                        SELECT state,count(*) total FROM publication_intents GROUP BY state
                        """)),
                Map.entry("usage",db.queryForList("""
                        SELECT provider,day,sum(reserved) reserved,sum(actual) actual,
                           sum(CASE WHEN actual IS NULL THEN 1 ELSE 0 END) unresolved,
                           sum(coalesce(actual,reserved)) budgeted,
                           sum(CASE WHEN actual IS NULL AND EXISTS (
                              SELECT 1 FROM usage_estimates e WHERE e.provider=u.provider AND e.operation=u.operation
                                AND e.reserved=u.reserved AND e.approval LIKE 'ESTIMATE:%'
                           ) THEN reserved ELSE 0 END) estimated
                        FROM api_usage u GROUP BY provider,day ORDER BY day DESC LIMIT 30
                        """)),
                Map.entry("assessments",db.queryForList("""
                        SELECT news_id,profile,prompt,policy,threshold,score,route
                        FROM shadow_assessments ORDER BY rowid DESC LIMIT 30
                        """)));
    }

    @PostMapping("/news/{id}/restore")
    public Map<String,Boolean> restore(@PathVariable long id) {
        if (!assessment.restore(id)) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("ok",true);
    }

    @GetMapping("/news/{id}")
    public Map<String,Object> news(@PathVariable long id) {
        return Map.of("associations",db.queryForList("""
                SELECT profile,prompt,response FROM association_previews WHERE news_id=? ORDER BY rowid DESC LIMIT 3
                """,id),"videos",db.queryForList("""
                SELECT position,source,caption,score,rights_until FROM video_options WHERE version=(SELECT version FROM video_list_heads WHERE news_id=?) ORDER BY position
                """,id));
    }

    @GetMapping("/profile/{version}")
    public Profile profile(@PathVariable String version) {
        return db.query("SELECT version,body FROM editorial_profiles WHERE version=?",
             (rs,i)->new Profile(rs.getString(1),rs.getString(2)),version).stream().findFirst()
             .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping("/profile")
    public Map<String,Boolean> add(@RequestBody Profile profile) {
        if (profile.version()==null || !profile.version().matches("[A-Za-z0-9._-]{1,60}") ||
                profile.body()==null || profile.body().isBlank() || profile.body().length()>12000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try {
            editorial.addProfile(profile.version(),profile.body(),Instant.now());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return Map.of("ok",true);
    }

    @PostMapping("/activate")
    public Map<String,Boolean> activate(@RequestBody Activation request) {
        if (request.version()==null || !editorial.activate(request.version(),request.expected()))
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        return Map.of("ok",true);
    }

    @PostMapping("/settings")
    @Transactional
    public Map<String,Boolean> settings(@RequestBody Settings request) {
        if (request.newsMode()==null || !Set.of("off","shadow","news-v1","news-v2").contains(request.newsMode()) ||
                request.v1Threshold()<0 || request.v1Threshold()>100 || request.v2Threshold()<0 || request.v2Threshold()>100 ||
                (!"off".equals(request.newsMode()) && !integrations.get("news")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (request.videoFirst()!=null) {
            if (!Set.of("youtube","tiktok").contains(request.videoFirst()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            settings.put("video.first",request.videoFirst());
        }
        settings.put("ranker.news.mode",request.newsMode());
        settings.put("ranker.news.threshold.v1",Integer.toString(request.v1Threshold()));
        settings.put("ranker.news.threshold.v2",Integer.toString(request.v2Threshold()));
        settings.put("v2.pause.associations",Boolean.toString(request.pauseAssociations()));
        settings.put("v2.pause.ranking",Boolean.toString(request.pauseRanking()));
        return Map.of("ok",true);
    }
}

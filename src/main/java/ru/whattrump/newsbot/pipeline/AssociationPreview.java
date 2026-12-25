package ru.whattrump.newsbot.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.editorial.EditorialStore;
import ru.whattrump.newsbot.ops.BudgetLedger;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.video.AssociationGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class AssociationPreview {
    private final JdbcTemplate db;
    private final AssociationGenerator generator;
    private final EditorialStore editorial;
    private final ObjectMapper json;
    private final BudgetLedger budget;
    private final boolean enabled;
    private final ru.whattrump.newsbot.ops.RuntimeSettings settings;
    private final ru.whattrump.newsbot.video.VideoSuggestions videos;
    private MemePatterns patterns = new MemePatterns("none",List.of());

    public AssociationPreview(JdbcTemplate db, AssociationGenerator generator, EditorialStore editorial,
                       ObjectMapper json,ru.whattrump.newsbot.video.VideoSuggestions videos,ru.whattrump.newsbot.ops.RuntimeSettings settings,@Value("${app.v2.associations-preview:false}") boolean enabled,
                       @Value("${app.v2.associations-daily-microusd:0}") long daily,
                       @Value("${app.v2.associations-monthly-microusd:0}") long monthly) {
        this.db=db;
        this.generator=generator;
        this.editorial=editorial;
        this.json=json;
        this.videos=videos;
        this.settings=settings;
        this.enabled=enabled && daily>0 && monthly>0;
        this.budget=new BudgetLedger(db,Clock.systemUTC(),"deepseek-associations",daily,monthly);
    }

    @org.springframework.beans.factory.annotation.Value("${app.v2.meme-patterns-file:}")
    void loadPatterns(String filename) throws java.io.IOException {
        if (!enabled || filename.isBlank()) return;
        byte[] bytes;
        try (var stream = java.nio.file.Files.newInputStream(java.nio.file.Path.of(filename))) {
            bytes=stream.readNBytes(128001);
        }
        if (bytes.length>128000) throw new IllegalArgumentException("Слишком большой файл паттернов");
        var root=json.readTree(bytes);
        String version=root.path("version").asText();
        if (!version.matches("[a-f0-9]{64}") || !root.path("patterns").isArray())
            throw new IllegalArgumentException("Неверная версия библиотеки паттернов");
        List<String> phrases=new java.util.ArrayList<>();
        for (var pattern : root.path("patterns")) {
            String description=pattern.path("description").asText();
            if (description.isBlank()) continue;
            phrases.add(description.substring(0,Math.min(description.length(),260)));
            if (phrases.size()==5) break;
        }
        patterns=new MemePatterns(version,List.copyOf(phrases));
    }

    boolean enabled() { return enabled; }

    /** Готовит ассоциации и передаёт их настроенному подбору редакторских видео. */
    void observe(News news) {
        if (!enabled || "true".equals(settings.get("v2.pause.associations")) || news.getPublishedAt()==null) return;
        try {
            Instant before=news.getPublishedAt().toInstant(ZoneOffset.UTC);
            var active=db.query("""
                    SELECT p.version,p.body FROM editorial_active a JOIN editorial_profiles p ON a.version=p.version
                    WHERE p.available<?
                    """,(rs,i)->new Profile(rs.getString(1),rs.getString(2)),before.toEpochMilli());
            boolean autonomous=videos.autonomousTikTokActive();
            if (active.isEmpty() && !autonomous) return;
            var profile=active.isEmpty()
                    ? new Profile("steadyfetch-default","Короткие русскоязычные разговорные видеореакции.")
                    : active.getFirst();
            String cluster=news.getHash()==null || news.getHash().isBlank() ? "news/"+news.getId() : news.getHash();
            var examples=editorial.examples(cluster,news.getTitle(),before,true).stream()
                                        .map(e->e.decision().name()+": "+e.text().substring(0,Math.min(260,e.text().length()))).toList();
            MemePatterns activePatterns=patterns;
            if ("none".equals(patterns.version())) {
                var bundle=db.query("""
                        SELECT version,body FROM editorial_pattern_bundles WHERE profile=? AND available<?
                        """,(rs,i)->java.util.Map.entry(rs.getString(1),rs.getString(2)),
                        profile.version(),before.toEpochMilli()).stream().findFirst();
                if (bundle.isPresent()) {
                    var values=json.readTree(bundle.get().getValue());
                    var selected=new java.util.ArrayList<String>();
                    values.forEach(v->selected.add(v.asText()));
                    activePatterns=new MemePatterns(bundle.get().getKey(),List.copyOf(selected));
                }
            }
            String profileBody=profile.body();
            if (autonomous) {
                profileBody+="""

                        Для поля ru ищи сценки так, как их называют сами авторы коротких видео.
                        Первый запрос каждой идеи: 3–6 слов, конкретный предмет или место, действие или реакция,
                        жанровый маркер «юмор», «скетч» или «реакция». Второй запрос использует другой угол той же
                        сцены или синонимы. Три идеи должны давать разные сцены и разные предметы поиска.
                        Например: «очередь в поликлинике скетч», «пассажир опоздал на поезд юмор».
                        Запрещены пересказы заголовка, даты, город и придуманные метафоры без узнаваемой бытовой
                        ситуации. Если образ метафорический, переведи его в реальные предметы и действия,
                        по которым автор мог подписать ролик. Один из трёх сюжетов пусть будет широкой реакцией
                        с простым контекстом, которую легко найти. Риск news отмечай для сводок,
                        а не для самостоятельных сценок.
                        """;
            }
            String revision=(autonomous ? "steadyfetch-v2/" : "")+AssociationGenerator.VERSION+"/"+activePatterns.version()+"/"+
                    ru.whattrump.newsbot.ranking.ShadowReplay.snapshot(news);
            var prior=db.queryForList("""
                    SELECT response FROM association_previews WHERE news_id=? AND profile=? AND prompt=?
                    """,String.class,news.getId(),profile.version(),revision);
            ru.whattrump.newsbot.video.AssociationV41 answer;
            if (prior.isEmpty()) {
                answer=generator.generate("news/"+news.getId()+"/"+profile.version()+"/"+revision,news.getTitle(),
                        java.util.Objects.toString(news.getText(),""),profile.version(),profileBody,activePatterns.version(),activePatterns.descriptions(),java.util.stream.Stream.concat(examples.stream(),
                                editorial.historicalStyle(news.getTitle(),news.getText(),before).stream()
                                .map(t->"Публичный пример стиля без редакторской оценки: "+t)).toList(),budget);
                db.update("""
                        INSERT INTO association_previews(news_id,profile,prompt,response)
                        VALUES(?,?,?,?) ON CONFLICT DO NOTHING
                        """,news.getId(),profile.version(),revision,json.writeValueAsString(answer));
            } else {
                answer=ru.whattrump.newsbot.video.AssociationV41.parse(prior.getFirst());
            }
            videos.prepare(news.getId(),answer,news.getTitle());
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            LoggerFactory.getLogger(AssociationPreview.class).warn("Association preview #{} ({})",
                    news.getId(),e instanceof RuntimeException runtime ? ru.whattrump.newsbot.llm.StructuredOutput.diagnostic(runtime) : e.getClass().getSimpleName());
        }
    }

    private record MemePatterns(String version,List<String> descriptions) {}

    private record Profile(String version,String body) {}
}

package ru.whattrump.newsbot.video;

import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

public final class MediaLibrary implements VideoProvider {
    private final JdbcTemplate db;
    private final Clock clock;

    public MediaLibrary(JdbcTemplate db, Clock clock) {
        this.db=db;
        this.clock=clock;
    }

    @Override public Source source() { return Source.LIBRARY; }

    public void approve(String provider, Clip clip, String tags, String proof) {
        if (provider.isBlank() || clip.id().isBlank() || proof.isBlank() || clip.rightsUntil()==null ||
                !clip.rightsUntil().isAfter(clock.instant())) throw new IllegalArgumentException();
        db.update("""
                INSERT INTO media_assets(provider,external_id,caption,tags,seconds,views,hash,proof,rights_until,approved,preview_allowed,preview_until)
                VALUES(?,?,?,?,?,?,?,?,?,1,0,0)
                ON CONFLICT(provider,external_id) DO UPDATE SET caption=excluded.caption,tags=excluded.tags,
                  seconds=excluded.seconds,views=excluded.views,hash=excluded.hash,proof=excluded.proof,
                  rights_until=excluded.rights_until,approved=1,preview_allowed=0,preview_until=0
                """,provider,clip.id(),clip.caption(),tags.toLowerCase(Locale.ROOT),clip.seconds(),
                clip.views(),clip.hash(),proof,clip.rightsUntil().toEpochMilli());
    }

    public void revoke(long id) {
        db.update("UPDATE media_assets SET approved=0,preview_allowed=0,preview_until=0 WHERE id=?",id);
    }

    public boolean used(long id,String publication) {
        return db.update("""
                INSERT INTO media_usage(asset,publication,at) VALUES (?,?,?)
                ON CONFLICT(asset,publication) DO NOTHING
                """,id,publication,clock.millis())==1;
    }

    private record Match(Clip clip, int score) {}
    private static final java.util.Set<String> STOP=java.util.Set.of(
            "мем","мемы","скетч","прикол","реакция","реакции","видео","когда","очень","вместо");
    private static java.util.Set<String> words(String text) {
        return new java.util.HashSet<>(java.util.Arrays.asList(
                text.toLowerCase(Locale.ROOT).replace('ё','е').split("[^\\p{L}\\p{N}]+")));
    }

    @Override public List<Clip> search(String phrase) {
        return find(List.of(phrase),false,20);
    }

    List<Clip> fallback(List<String> queries) {
        return find(queries,true,6);
    }

    private List<Clip> find(List<String> queries, boolean fallback, int limit) {
        var terms=new java.util.HashSet<String>();
        queries.forEach(q->terms.addAll(words(q)));
        terms.removeIf(w->w.length()<3 || STOP.contains(w));
        return db.query("""
                SELECT a.*, (SELECT max(at) FROM media_usage WHERE asset=a.id) last_used
                FROM media_assets a WHERE approved=1 AND rights_until>? AND hash IS NOT NULL
                  AND seconds BETWEEN 3 AND 200 AND trim(proof)<>''
                  AND NOT EXISTS (SELECT 1 FROM editor_video_history h WHERE h.sha256=a.hash AND h.shown_at>?)
                ORDER BY last_used,id
                """, (rs,i) -> {
            long last=rs.getLong("last_used");
            Instant lastUse=rs.wasNull()?null:Instant.ofEpochMilli(last);
            if (fallback && lastUse!=null && lastUse.plusSeconds(30L*86400).isAfter(clock.instant())) return null;
            long count=rs.getLong("views");
            Long views=rs.wasNull()?null:count;
            var caption=rs.getString("caption");
            var tags=words(rs.getString("tags"));
            var description=words(caption);
            int score=terms.stream().mapToInt(w->(tags.contains(w)?2:0)+(description.contains(w)?1:0)).sum();
            return new Match(new Clip(rs.getString("id"),caption,rs.getInt("seconds"),views,rs.getString("hash"),
                    lastUse,Instant.ofEpochMilli(rs.getLong("rights_until"))),score);
        },clock.millis(),clock.instant().minus(java.time.Duration.ofDays(7)).toEpochMilli()).stream().filter(java.util.Objects::nonNull).filter(m->fallback || m.score()>0)
                .sorted(java.util.Comparator.comparingInt(Match::score).reversed()).limit(limit)
                .map(Match::clip).toList();
    }
}

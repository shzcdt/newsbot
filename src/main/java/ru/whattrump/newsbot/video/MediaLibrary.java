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

    @Override public List<Clip> search(String phrase) {
        if (phrase.isBlank()) return List.of();
        return db.query("""
                SELECT a.*, (SELECT max(at) FROM media_usage WHERE asset=a.id) last_used
                FROM media_assets a WHERE approved=1 AND rights_until>? AND instr(tags,?)>0
                ORDER BY last_used,id LIMIT 20
                """, (rs,i) -> {
            long last = rs.getLong("last_used");
            Instant lastUse = rs.wasNull() ? null : Instant.ofEpochMilli(last);
            long count = rs.getLong("views");
            Long views = rs.wasNull() ? null : count;
            return new Clip(rs.getString("id"),rs.getString("caption"),rs.getInt("seconds"),
                    views,rs.getString("hash"),
                    lastUse,Instant.ofEpochMilli(rs.getLong("rights_until")));
        },clock.millis(),phrase.strip().toLowerCase(Locale.ROOT));
    }
}

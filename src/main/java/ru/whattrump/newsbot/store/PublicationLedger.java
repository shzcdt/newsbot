package ru.whattrump.newsbot.store;

import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.whattrump.newsbot.config.AppProperties;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

@Service
@DependsOn("schemaMigrator")
public class PublicationLedger {
    private final JdbcTemplate db;
    private final AppProperties props;

    public PublicationLedger(JdbcTemplate db, AppProperties props) {
        this.db = db;
        this.props = props;
    }

    private String channel() {
        return props.channelUsername().toLowerCase(Locale.ROOT);
    }

    private String key(Draft d) {
        if (d.getNewsId() != null) return "news/" + d.getNewsId();
        return "digest/" + d.getCreatedAt().atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ZoneId.of(props.timezone())).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private String revision(Draft d, String sha) {
        return UUID.nameUUIDFromBytes(Arrays.toString(new Object[]{d.getId(), d.getNewsId(),
                sha, field(d.getText()), field(d.getImageUrl()), field(d.getVideoPath()), d.getCreatedAt()})
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private String field(String value) {
        return value == null ? "-" : value.length() + ":" + value;
    }

    public String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** Claim once before contacting Telegram. An ambiguous send stays in revising. */
    @Transactional
    public boolean claimLegacy(Draft draft) {
        if (draft.getNewsId()==null || draft.getTgMessageId()==null) return false;
        return db.update("""
                INSERT INTO moderation_cards(draft_id,revision,token,editor,chat,message,stage,channel)
                SELECT d.id,?,?,?, ?,d.tg_message_id,'revising',?
                FROM drafts d JOIN news n ON n.id=d.news_id
                WHERE d.id=? AND d.news_id=? AND d.text=? AND d.tg_message_id=?
                  AND d.status='sent' AND n.status='sent' AND d.channel_message_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM publication_intents WHERE draft_id=d.id OR logical_key=?)
                  AND NOT EXISTS (SELECT 1 FROM drafts x WHERE x.news_id=d.news_id AND x.id<>d.id
                      AND (x.channel_message_id IS NOT NULL OR x.status IN ('sent','published')))
                  AND NOT EXISTS (SELECT 1 FROM draft_media_choice WHERE draft_id=d.id)
                ON CONFLICT(draft_id) DO NOTHING
                """,revision(draft,""),token(),props.editorChatId(),props.editorChatId(),channel(),
                draft.getId(),draft.getNewsId(),draft.getText(),draft.getTgMessageId(),key(draft))==1;
    }

    public void bind(Draft d, String token) { bind(d, token, null); }

    @Transactional
    public void bind(Draft d, String token, MediaSnapshot media) {
        db.update("DELETE FROM moderation_media WHERE draft_id=?", d.getId());
        if (media != null) {
            db.update("INSERT INTO moderation_media VALUES (?,?,?,?)",
                    d.getId(), media.kind(), media.sha256(), media.payload());
        }
        if (media!=null && "video".equals(media.kind())) {
            db.update("""
                    INSERT INTO editor_video_history(sha256,shown_at) VALUES (?,?)
                    ON CONFLICT(sha256) DO UPDATE SET shown_at=max(shown_at,excluded.shown_at)
                    """,media.sha256(),System.currentTimeMillis());
        }
        String sha = media == null ? "" : media.sha256();
        db.update("""
                INSERT OR REPLACE INTO moderation_cards
                (draft_id,revision,token,editor,chat,message,stage,channel) VALUES(?,?,?,?,?,?,'ready',?)
                """, d.getId(), revision(d, sha), token, props.editorChatId(), props.editorChatId(),
                d.getTgMessageId(), channel());
    }

    public static long editorCutoff() {
        return System.currentTimeMillis()-java.time.Duration.ofDays(7).toMillis();
    }

    /** Initial card may attach current public media or an editor-preview-only asset from the current list. */
    public boolean attachInitial(Draft draft,long asset,int position,String hash,String version) {
        return db.update("""
                INSERT INTO draft_media_choice(draft_id,asset_id,position,sha256,list_version)
                SELECT d.id,a.id,?,?,? FROM drafts d
                JOIN video_list_heads h ON h.news_id=d.news_id AND h.version=?
                JOIN video_options s ON s.version=h.version AND s.position=? AND s.rights_until>?
                JOIN media_assets a ON a.id=? AND a.hash=? AND
                    ((a.approved=1 AND a.rights_until>?) OR (a.preview_allowed=1 AND a.preview_until>?))
                    AND ((s.source='LIBRARY' AND CAST(a.id AS TEXT)=s.asset)
                         OR (s.source IN ('TIKTOK','YOUTUBE') AND a.provider=lower(s.source) AND a.external_id=s.asset))
                WHERE d.id=? AND d.status='new' AND d.tg_message_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM editor_video_history h2 WHERE h2.sha256=a.hash AND h2.shown_at>?)
                  AND NOT EXISTS (SELECT 1 FROM draft_media_choice other JOIN drafts pending ON pending.id=other.draft_id
                      WHERE other.sha256=a.hash AND pending.status='new' AND pending.tg_message_id IS NULL
                        AND unixepoch(pending.created_at)>unixepoch('now','-15 minutes'))
                ON CONFLICT(draft_id) DO NOTHING
                """,position,hash,version,version,position,System.currentTimeMillis(),
                asset,hash,System.currentTimeMillis(),System.currentTimeMillis(),draft.getId(),editorCutoff())==1;
    }

    @Transactional
    public boolean beginRevision(Draft draft,String token,Long assetId,Integer position,String hash) {
        return beginRevision(draft,token,assetId,position,hash,null);
    }

    @Transactional
    public boolean beginRevision(Draft draft,String token,Long assetId,Integer position,String hash,String listVersion) {
        if (db.update("""
                UPDATE moderation_cards SET stage='revising',token=? WHERE draft_id=? AND token=?
                AND stage='ready' AND EXISTS (SELECT 1 FROM drafts WHERE id=? AND status='sent')
                AND NOT EXISTS (SELECT 1 FROM publication_intents WHERE draft_id=?)
                AND (? IS NULL OR EXISTS (SELECT 1 FROM media_assets WHERE id=? AND hash=? AND
                  ((approved=1 AND rights_until>?) OR (preview_allowed=1 AND preview_until>?))))
                """,token(),draft.getId(),token,draft.getId(),draft.getId(),assetId,assetId,
                hash,System.currentTimeMillis(),System.currentTimeMillis())!=1) return false;
        db.update("DELETE FROM draft_media_choice WHERE draft_id=?",draft.getId());
        if (assetId!=null) db.update("INSERT INTO draft_media_choice(draft_id,asset_id,position,sha256,list_version) VALUES(?,?,?,?,?)",
                draft.getId(),assetId,position,hash,listVersion);
        return true;
    }

    /** Оператор сверил чат. Закрываем неопределённую карточку без сетевого повтора. */
    @Transactional
    public boolean closeStalledRevision(long draft) {
        if (db.update("""
                UPDATE moderation_cards SET stage='closed',token=? WHERE draft_id=? AND stage='revising'
                AND NOT EXISTS (SELECT 1 FROM publication_intents WHERE draft_id=?)
                """,token(),draft,draft)!=1) return false;
        db.update("DELETE FROM draft_media_choice WHERE draft_id=?",draft);
        db.update("DELETE FROM moderation_media WHERE draft_id=?",draft);
        db.update("UPDATE drafts SET status='recovered' WHERE id=? AND status='sent'",draft);
        db.update("""
                UPDATE news SET status='revision_review' WHERE status='sent' AND id=(SELECT news_id FROM drafts WHERE id=?)
                AND NOT EXISTS (SELECT 1 FROM drafts WHERE news_id=news.id AND id<>? AND status IN ('sent','published'))
                """,draft,draft);
        return true;
    }

    public boolean hasApprovedVideo(long id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM draft_media_choice dc JOIN media_assets a ON a.id=dc.asset_id
                    JOIN moderation_media m ON m.draft_id=dc.draft_id
                    WHERE dc.draft_id=? AND m.kind='video' AND a.approved=1 AND a.rights_until>?
                    AND a.hash=dc.sha256 AND m.sha256=dc.sha256)
                """,Boolean.class,id,System.currentTimeMillis()));
    }

    public MediaSnapshot media(Draft d) {
        return db.query("SELECT kind,sha256,payload FROM moderation_media WHERE draft_id=?",
                (rs,i) -> {
                    var media = new MediaSnapshot(rs.getString("kind"),rs.getBytes("payload"));
                    if (!media.sha256().equals(rs.getString("sha256")))
                        throw new IllegalStateException("Содержимое медиа изменилось");
                    return media;
                }, d.getId()).stream().findFirst().orElse(null);
    }

    public Long lookup(String token, long editor, long chat, long message) {
        return db.queryForList("""
                SELECT draft_id FROM moderation_cards WHERE token=? AND editor=? AND chat=? AND message=? AND channel=?
                """, Long.class, token, editor, chat, message, channel()).stream().findFirst().orElse(null);
    }

    @Transactional
    public boolean advance(Draft d, String token, String action, String next) {
        // Начинаем с записи, чтобы SQLite не повышала устаревшую read-транзакцию.
        if (db.update("UPDATE moderation_cards SET stage=stage WHERE draft_id=? AND token=?",
                d.getId(), token) != 1) return false;
        return advance(d, token, action, next, media(d));
    }

    @Transactional
    public boolean advance(Draft d, String token, String action, String next, MediaSnapshot media) {
        String sha = media == null ? "" : media.sha256();
        String from = switch (action) {
            case "pub", "more", "rej" -> "ready";
            case "cancel", "pubok" -> "confirm";
            default -> throw new IllegalArgumentException("Неизвестная кнопка");
        };
        String to = switch (action) {
            case "pub" -> "confirm";
            case "rej", "pubok" -> "closed";
            default -> "ready";
        };
        int changed = db.update("""
                UPDATE moderation_cards SET stage=?, token=?
                WHERE draft_id=? AND token=? AND revision=? AND message=? AND stage=? AND channel=?
                AND ? = coalesce((SELECT sha256 FROM moderation_media WHERE draft_id=?),'')
                AND ('pubok'<>? OR ?<>1 OR EXISTS (
                     SELECT 1 FROM draft_media_choice dc JOIN media_assets a ON a.id=dc.asset_id
                     WHERE dc.draft_id=? AND a.approved=1 AND a.rights_until>? AND a.hash=dc.sha256 AND dc.sha256=?))
                AND ('pubok'<>? OR NOT EXISTS (
                     SELECT 1 FROM draft_media_choice dc LEFT JOIN media_assets a ON a.id=dc.asset_id
                     WHERE dc.draft_id=? AND (a.id IS NULL OR a.approved<>1 OR a.rights_until<=?
                         OR a.hash IS NOT dc.sha256 OR dc.sha256 IS NOT ?)))
                AND EXISTS (SELECT 1 FROM drafts WHERE id=? AND status='sent' AND channel_message_id IS NULL
                    AND tg_message_id=? AND text IS ? AND image_url IS ? AND video_path IS ? AND news_id IS ?)
                """, to, next, d.getId(), token, revision(d, sha), d.getTgMessageId(), from, channel(), sha, d.getId(), action, media!=null && "video".equals(media.kind())?1:0,
                d.getId(),System.currentTimeMillis(),sha,action,d.getId(),System.currentTimeMillis(),sha,
                d.getId(), d.getTgMessageId(), d.getText(), d.getImageUrl(), d.getVideoPath(), d.getNewsId());
        if (changed != 1) return false;
        if (d.getNewsId()!=null && "rej".equals(action)) {
            recordNews(d,"NEWS_REJECT");
        }
        if ("rej".equals(action)) {
            db.update("UPDATE drafts SET status='rejected' WHERE id=?", d.getId());
            db.update("UPDATE news SET status='rejected' WHERE id=? AND status='sent'", d.getNewsId());
        }
        if (!"pubok".equals(action)) return true;
        return db.update("""
                INSERT INTO publication_intents(channel,logical_key,draft_id,revision,state)
                SELECT ?,?,?,?,'sending' WHERE NOT EXISTS (
                    SELECT 1 FROM drafts WHERE news_id=? AND (channel_message_id IS NOT NULL OR status='published'))
                ON CONFLICT(channel,logical_key) DO NOTHING
                """, channel(), key(d), d.getId(), revision(d, sha), d.getNewsId()) == 1;
    }

    private void recordNews(Draft d, String kind) {
        db.update("""
                INSERT INTO editorial_events(action,cluster,body,kind,at)
                SELECT ?,coalesce(nullif(hash,''),'news/'||id),coalesce(title,'')||' '||coalesce(text,''),?,?
                FROM news WHERE id=? ON CONFLICT(action) DO NOTHING
                """, kind+"/"+d.getId(),kind,System.currentTimeMillis(),d.getNewsId());
    }

    public void recordTextRevision(Draft draft,String token) {
        recordEvent(draft,"TEXT_REWRITE","rewrite/"+token);
    }

    private void recordEvent(Draft draft,String kind,String action) {
        db.update("""
                INSERT INTO editorial_events(action,cluster,body,kind,at)
                SELECT ?,coalesce(nullif(hash,''),'news/'||id),?,?,? FROM news WHERE id=?
                ON CONFLICT(action) DO NOTHING
                """,action,draft.getText(),kind,System.currentTimeMillis(),draft.getNewsId());
    }

    private void recordSelectedMedia(Draft d) {
        long now=System.currentTimeMillis();
        db.update("""
                INSERT INTO media_usage(asset,publication,at)
                SELECT asset_id,?,? FROM draft_media_choice WHERE draft_id=?
                ON CONFLICT(asset,publication) DO NOTHING
                """,channel()+"/"+key(d),now,d.getId());
        db.update("""
                INSERT INTO editorial_events(action,cluster,body,kind,asset,at)
                SELECT ?,coalesce(nullif(n.hash,''),'news/'||n.id),a.caption,'MEME_APPROVE',a.provider||'/'||a.external_id,?
                FROM draft_media_choice dc JOIN media_assets a ON a.id=dc.asset_id JOIN news n ON n.id=?
                WHERE dc.draft_id=? ON CONFLICT(action) DO NOTHING
                ""","media-publication/"+d.getId(),now,d.getNewsId(),d.getId());
    }

    public java.util.List<String> unresolved() {
        return db.query("""
                SELECT draft_id, logical_key FROM publication_intents
                WHERE channel=? AND state IN ('sending','unknown') ORDER BY draft_id DESC LIMIT 10
                """, (rs, i) -> "#" + rs.getLong("draft_id") + " (" + rs.getString("logical_key") + ")", channel());
    }

    public void finish(Draft d, Long message) {
        int count = db.update("""
                UPDATE publication_intents SET state=?, message_id=?
                WHERE channel=? AND logical_key=? AND draft_id=? AND state='sending'
                """, message == null ? "unknown" : "published", message, channel(), key(d), d.getId());
        if (count != 1) throw new IllegalStateException("Слот отправки потерян");
        if (message!=null && d.getNewsId()!=null) {
            recordNews(d,"NEWS_APPROVE");
            recordEvent(d,"TEXT_APPROVE","style-publication/"+d.getId());
            recordSelectedMedia(d);
        }
    }
}

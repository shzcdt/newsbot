package ru.whattrump.newsbot.ops;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import java.util.Objects;

/** Дополнительные миграции поверх исходной schema.sql. */
@Component
@DependsOnDatabaseInitialization
public class SchemaMigrator {
    private static final String V1 = "ALTER TABLE drafts ADD COLUMN video_path TEXT";
    private static final String V2 = """
            CREATE TABLE publication_intents (
                channel TEXT NOT NULL, logical_key TEXT NOT NULL, draft_id INTEGER NOT NULL,
                revision TEXT NOT NULL, state TEXT NOT NULL, message_id INTEGER,
                PRIMARY KEY(channel, logical_key))
            """;
    private static final String V3 = """
            CREATE TABLE moderation_cards (
                draft_id INTEGER PRIMARY KEY, revision TEXT NOT NULL, token TEXT NOT NULL UNIQUE,
                editor INTEGER NOT NULL, chat INTEGER NOT NULL, message INTEGER NOT NULL,
                stage TEXT NOT NULL, channel TEXT NOT NULL)
            """;
    private static final String V4 = """
            CREATE TABLE editorial_profiles(version TEXT PRIMARY KEY,body TEXT NOT NULL,available INTEGER NOT NULL);
            CREATE TABLE editorial_active(singleton INTEGER PRIMARY KEY CHECK(singleton=1),version TEXT);
            INSERT INTO editorial_active(singleton) VALUES(1);
            CREATE TABLE editorial_events(action TEXT PRIMARY KEY,cluster TEXT NOT NULL,body TEXT NOT NULL,
                kind TEXT NOT NULL,asset TEXT,reason TEXT,at INTEGER NOT NULL);
            CREATE INDEX events_history ON editorial_events(kind,at,cluster);
            CREATE TABLE shadow_assessments(news_id INTEGER NOT NULL,input_hash TEXT NOT NULL,model TEXT NOT NULL,
                profile TEXT NOT NULL,prompt TEXT NOT NULL,policy TEXT NOT NULL,threshold INTEGER NOT NULL,
                response TEXT NOT NULL,score INTEGER NOT NULL,route TEXT NOT NULL,
                PRIMARY KEY(news_id,input_hash,model,profile,prompt,policy,threshold))
            """;
    private static final String V5 = """
            CREATE TABLE api_usage(provider TEXT NOT NULL,operation TEXT NOT NULL,day TEXT NOT NULL,
                reserved INTEGER NOT NULL CHECK(reserved>0),actual INTEGER CHECK(actual>=0),
                PRIMARY KEY(provider,operation));
            CREATE INDEX usage_period ON api_usage(provider,day)
            """;
    private static final String V6 = """
            CREATE TABLE media_assets(
              id INTEGER PRIMARY KEY,provider TEXT NOT NULL,external_id TEXT NOT NULL,caption TEXT NOT NULL,
              tags TEXT NOT NULL,seconds INTEGER NOT NULL,views INTEGER,hash TEXT,proof TEXT NOT NULL,
              rights_until INTEGER NOT NULL,approved INTEGER NOT NULL DEFAULT 0,UNIQUE(provider,external_id));
            CREATE TABLE media_usage(asset INTEGER NOT NULL REFERENCES media_assets(id),
               publication TEXT NOT NULL,at INTEGER NOT NULL,PRIMARY KEY(asset,publication))
            """;
    private static final String V7 = """
            CREATE TABLE moderation_media(draft_id INTEGER PRIMARY KEY, kind TEXT NOT NULL,
                sha256 TEXT NOT NULL, payload BLOB NOT NULL)
            """;
    private static final String V8 = """
            CREATE TABLE usage_reconciliation(provider TEXT NOT NULL, operation TEXT NOT NULL,
                actual INTEGER NOT NULL, reference TEXT NOT NULL, verified_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY(provider, operation))
            """;
    private static final String V9 = """
            CREATE TABLE candidate_leases(news_id INTEGER PRIMARY KEY, owner TEXT NOT NULL,
                expires INTEGER NOT NULL,stage TEXT NOT NULL CHECK(stage IN ('prepare','delivery')))
            """;
    private static final String V10 = """
            CREATE TABLE association_previews(news_id INTEGER NOT NULL, profile TEXT NOT NULL,
                prompt TEXT NOT NULL,response TEXT NOT NULL,PRIMARY KEY(news_id,profile,prompt))
            """;
    private static final String V11 = """
            CREATE TABLE video_suggestions(news_id INTEGER NOT NULL,position INTEGER NOT NULL,
                source TEXT NOT NULL,asset TEXT NOT NULL,caption TEXT NOT NULL,score INTEGER NOT NULL,
                rights_until INTEGER NOT NULL,PRIMARY KEY(news_id,position),UNIQUE(news_id,source,asset))
            """;
    private static final String V12 = """
            CREATE TABLE draft_media_choice(draft_id INTEGER PRIMARY KEY,asset_id INTEGER NOT NULL,
                position INTEGER NOT NULL, sha256 TEXT NOT NULL)
            """;
    private static final String V13 = """
            CREATE TABLE video_lists(version TEXT PRIMARY KEY,news_id INTEGER NOT NULL,
                policy TEXT NOT NULL,created INTEGER NOT NULL);
            CREATE TABLE video_list_heads(news_id INTEGER PRIMARY KEY,version TEXT NOT NULL);
            CREATE TABLE video_options(version TEXT NOT NULL,position INTEGER NOT NULL,source TEXT NOT NULL,
                asset TEXT NOT NULL,caption TEXT NOT NULL,score INTEGER NOT NULL,rights_until INTEGER NOT NULL,
                PRIMARY KEY(version,position));
            ALTER TABLE draft_media_choice ADD COLUMN list_version TEXT
            """;
    private static final String V14 = """
            CREATE TABLE editorial_history(channel TEXT NOT NULL, message_id INTEGER NOT NULL,
                published INTEGER NOT NULL, era TEXT NOT NULL, body TEXT NOT NULL, origin TEXT NOT NULL,
                PRIMARY KEY(channel,message_id));
            CREATE INDEX editorial_history_cutoff ON editorial_history(published);
            CREATE TABLE editorial_pattern_bundles(profile TEXT PRIMARY KEY, version TEXT NOT NULL,
                body TEXT NOT NULL, available INTEGER NOT NULL)
            """;
    private static final String V15 = """
            CREATE TABLE usage_estimates(provider TEXT NOT NULL, operation TEXT NOT NULL,
                reserved INTEGER NOT NULL CHECK(reserved>0), approval TEXT NOT NULL,
                recorded_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
                PRIMARY KEY(provider,operation))
            """;
    private static final String V16 = """
            ALTER TABLE media_assets ADD COLUMN preview_allowed INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE media_assets ADD COLUMN preview_until INTEGER NOT NULL DEFAULT 0;
            CREATE INDEX media_preview_expiry ON media_assets(preview_allowed,preview_until)
            """;
    private static final String V17 = """
            CREATE TABLE editor_video_history(sha256 TEXT PRIMARY KEY, shown_at INTEGER NOT NULL)
            """;
    private final JdbcTemplate jdbc;

    public SchemaMigrator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void migrate() {
        var source = Objects.requireNonNull(jdbc.getDataSource());
        new TransactionTemplate(new DataSourceTransactionManager(source))
                .executeWithoutResult(status -> applyVersions());
    }

    private void applyVersions() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS schema_versions (
                    version INTEGER PRIMARY KEY,
                    checksum TEXT NOT NULL,
                    applied_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);
        var scripts = java.util.List.of(V1, V2, V3, V4, V5, V6, V7, V8, V9, V10, V11, V12, V13, V14, V15, V16, V17);
        var versions = jdbc.queryForList("SELECT version FROM schema_versions ORDER BY version", Long.class);
        for (int i = 0; i < versions.size(); i++) {
            if (i >= scripts.size() || versions.get(i) != i + 1 ||
                    !checksum(scripts.get(i)).equals(jdbc.queryForObject(
                            "SELECT checksum FROM schema_versions WHERE version=?", String.class, i + 1))) {
                throw new IllegalStateException("Неизвестная версия или неверная контрольная сумма схемы");
            }
        }
        var types = jdbc.queryForList(
                "SELECT type FROM pragma_table_info('drafts') WHERE lower(name)='video_path'", String.class);
        if (types.isEmpty() && versions.isEmpty()) {
            jdbc.execute(V1);
        } else if (types.isEmpty() || !"TEXT".equalsIgnoreCase(types.getFirst())) {
            throw new IllegalStateException("Неверная схема drafts.video_path");
        }
        for (int i = versions.size(); i < scripts.size(); i++) {
            if (i > 0) {
                for (String statement : scripts.get(i).split(";")) jdbc.execute(statement);
            }
            if (i==16 && jdbc.queryForObject(
                    "SELECT count(*) FROM pragma_table_info('drafts') WHERE name='created_at'",Integer.class)>0) {
                jdbc.update("""
                        INSERT INTO editor_video_history(sha256,shown_at)
                        SELECT m.sha256,max(unixepoch(d.created_at)*1000)
                        FROM moderation_media m JOIN drafts d ON d.id=m.draft_id
                        WHERE m.kind='video' AND unixepoch(d.created_at) IS NOT NULL GROUP BY m.sha256
                        """);
            }
            jdbc.update("INSERT INTO schema_versions(version, checksum) VALUES (?, ?)", i + 1, checksum(scripts.get(i)));
        }
        jdbc.update("UPDATE publication_intents SET state='unknown' WHERE state='sending'");
    }

    private String checksum(String sql) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(sql.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

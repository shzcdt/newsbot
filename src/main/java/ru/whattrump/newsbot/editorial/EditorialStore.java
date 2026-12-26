package ru.whattrump.newsbot.editorial;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class EditorialStore {
    public enum Decision { NEWS_APPROVE, NEWS_REJECT, MEME_APPROVE, MEME_REJECT, MEME_NEXT, TEXT_REWRITE, TEXT_APPROVE }
    public record Example(String action, String cluster, String text, Decision decision, String reason, int relevance) {}
    private final JdbcTemplate db;

    public EditorialStore(JdbcTemplate db) { this.db = db; }

    public void addProfile(String version, String body, Instant available) {
        if (version.isBlank() || body.isBlank()) throw new IllegalArgumentException();
        db.update("INSERT INTO editorial_profiles(version,body,available) VALUES(?,?,?)",
                version,body,available.toEpochMilli());
    }

    public boolean activate(String version, String expected) {
        return db.update("""
                UPDATE editorial_active SET version=? WHERE singleton=1 AND version IS ?
                AND EXISTS (SELECT 1 FROM editorial_profiles WHERE version=? AND available<=?)
                """,version,expected,version,System.currentTimeMillis())==1;
    }

    public boolean record(String action, String cluster, String text, Decision decision,
                          String asset, String reason, Instant time) {
        if (action.isBlank() || cluster.isBlank() || text.isBlank() ||
                decision.name().startsWith("MEME_") != (asset!=null && !asset.isBlank())) {
            throw new IllegalArgumentException("Неверная привязка решения");
        }
        return db.update("""
                INSERT INTO editorial_events(action,cluster,body,kind,asset,reason,at)
                VALUES(?,?,?,?,?,?,?) ON CONFLICT(action) DO NOTHING
                """,action,cluster,text,decision.name(),asset,reason,time.toEpochMilli())==1;
    }

    private static Set<String> terms(String text) {
        return Arrays.stream(text.toLowerCase(Locale.ROOT).replace('ё','е').split("[^\\p{L}\\p{N}]+"))
                .filter(s -> s.length()>2).collect(Collectors.toSet());
    }

    public List<String> historicalStyle(String query, String text, Instant before) {
        Set<String> words=terms(query==null?"":query);
        if (words.isEmpty()) return List.of();
        String normalized=Objects.toString(text,"").strip();
        return db.queryForList("""
                SELECT body FROM editorial_history WHERE published<? ORDER BY published DESC LIMIT 500
                """,String.class,before.toEpochMilli()).stream()
                .filter(row->!row.strip().equals(normalized))
                .sorted(Comparator.comparingLong((String row)->terms(row).stream().filter(words::contains).count()).reversed())
                .filter(row->terms(row).stream().anyMatch(words::contains))
                .distinct().limit(2).map(row->row.substring(0,Math.min(260,row.length()))).toList();
    }

    public List<Example> examples(String cluster, String query, Instant before, boolean memes) {
        return examples(cluster,query,before,memes?Decision.MEME_APPROVE:Decision.NEWS_APPROVE,
                memes?Decision.MEME_REJECT:Decision.NEWS_REJECT);
    }

    public List<Example> styleExamples(String cluster,String query,Instant before) {
        return examples(cluster,query,before,Decision.TEXT_APPROVE,Decision.TEXT_REWRITE);
    }

    private List<Example> examples(String cluster,String query,Instant before,Decision positive,Decision negative) {
        Set<String> words = terms(query==null?"":query);
        var rows = db.query("""
                WITH ranked AS (
                  SELECT *, row_number() OVER (PARTITION BY cluster,asset ORDER BY at DESC,rowid DESC) pos
                  FROM editorial_events WHERE cluster<>? AND at<? AND kind IN (?,?)
                )
                SELECT * FROM ranked WHERE pos=1 ORDER BY at DESC LIMIT 500
                """, (rs,i) -> {
            String text = rs.getString("body");
            Set<String> overlap = terms(text);
            overlap.retainAll(words);
            return new Example(rs.getString("action"),rs.getString("cluster"),text,
                    Decision.valueOf(rs.getString("kind")),rs.getString("reason"),overlap.size());
        },cluster,before.toEpochMilli(),positive.name(),negative.name());
        var counts = new EnumMap<Decision,Integer>(Decision.class);
        var seen = new HashSet<String>();
        List<Example> out = new ArrayList<>();
        rows.sort(Comparator.comparingInt(Example::relevance).reversed());
        for (var item : rows) {
            if (item.relevance()>0 && counts.getOrDefault(item.decision(),0)<3 && seen.add(item.cluster())) {
                counts.merge(item.decision(),1,Integer::sum);
                out.add(item);
            }
        }
        return List.copyOf(out);
    }
}

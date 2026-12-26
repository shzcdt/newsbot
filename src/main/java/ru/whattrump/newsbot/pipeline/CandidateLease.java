package ru.whattrump.newsbot.pipeline;

import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class CandidateLease {
    private final JdbcTemplate db;
    public CandidateLease(JdbcTemplate db) { this.db=db; }

    public String claim(long news, Instant now) {
        String token=UUID.randomUUID().toString();
        int claimed=db.update("""
                INSERT INTO candidate_leases(news_id,owner,expires,stage)
                SELECT ?,?,?,'prepare' WHERE EXISTS (SELECT 1 FROM news WHERE id=? AND status='new')
                ON CONFLICT(news_id) DO UPDATE SET owner=excluded.owner, expires=excluded.expires
                WHERE stage='prepare' AND expires<=?
                """,news,token,now.plusSeconds(600).toEpochMilli(),news,now.toEpochMilli());
        return claimed==1?token:null;
    }

    public boolean startDelivery(long news,String token,Instant now) {
        return db.update("""
                UPDATE candidate_leases SET stage='delivery'
                WHERE news_id=? AND owner=? AND stage='prepare' AND expires>?
                """,news,token,now.toEpochMilli())==1;
    }

    public void releasePreparation(long news,String token) {
        db.update("DELETE FROM candidate_leases WHERE news_id=? AND owner=? AND stage='prepare'",news,token);
    }

    public void finishDelivery(long news,String token) {
        db.update("""
                DELETE FROM candidate_leases WHERE news_id=? AND owner=? AND stage='delivery'
                  AND EXISTS (SELECT 1 FROM news WHERE id=? AND status<>'new')
                """,news,token,news);
    }
}

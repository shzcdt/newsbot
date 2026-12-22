package ru.whattrump.newsbot.ops;

import java.time.Clock;
import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;

/** Суммы в микро-USD. Неизвестный результат удерживает резерв. */
public final class BudgetLedger {
    private final JdbcTemplate db;
    private final Clock clock;
    private final long daily;
    private final long monthly;
    private final String provider;

    public BudgetLedger(JdbcTemplate db, Clock clock, String provider, long daily, long monthly) {
        if (daily<0 || monthly<0 || provider.isBlank()) throw new IllegalArgumentException();
        this.db=db;
        this.clock=clock;
        this.provider=provider;
        this.daily=daily;
        this.monthly=monthly;
    }

    public boolean reserve(String operation,long maximum) {
        if (isDeepSeek()) throw new IllegalStateException("Для DeepSeek требуется общий лимит");
        return reserve(operation,maximum,false,0,0);
    }

    public boolean reserveDeepSeek(String operation,long maximum,long totalDaily,long totalMonthly) {
        if (!isDeepSeek() || totalDaily<=0 || totalMonthly<=0) return false;
        return reserve(operation,maximum,true,totalDaily,totalMonthly);
    }

    private boolean isDeepSeek() {
        return provider.equals("deepseek") || provider.startsWith("deepseek-");
    }

    private boolean reserve(String operation,long maximum,boolean global,long totalDaily,long totalMonthly) {
        if (maximum<=0 || operation.isBlank()) throw new IllegalArgumentException();
        LocalDate day=LocalDate.now(clock);
        String month=day.withDayOfMonth(1).toString(), end=day.withDayOfMonth(1).plusMonths(1).toString();
        return db.update("""
                INSERT INTO api_usage(provider,operation,day,reserved)
                SELECT ?,?,?,? WHERE NOT EXISTS (
                 SELECT 1 FROM api_usage u WHERE (u.provider=? OR (?=1 AND (u.provider='deepseek' OR u.provider LIKE 'deepseek-%')))
                 AND ((?=1 AND u.actual IS NULL AND NOT EXISTS (
                     SELECT 1 FROM usage_estimates e WHERE e.provider=u.provider AND e.operation=u.operation
                     AND e.reserved=u.reserved AND e.approval LIKE 'ESTIMATE:%')) OR (u.actual>u.reserved
                 AND NOT EXISTS (SELECT 1 FROM usage_reconciliation r WHERE r.provider=u.provider
                     AND r.operation=u.operation AND r.actual=u.actual))))
                 AND (SELECT coalesce(sum(coalesce(actual,reserved)),0) FROM api_usage WHERE provider=? AND day=?)<=?
                 AND (SELECT coalesce(sum(coalesce(actual,reserved)),0) FROM api_usage
                      WHERE provider=? AND day>=? AND day<?)<=?
                 AND (?=0 OR (
                      (SELECT coalesce(sum(coalesce(actual,reserved)),0) FROM api_usage
                       WHERE (provider='deepseek' OR provider LIKE 'deepseek-%') AND day=?)<=?
                      AND (SELECT coalesce(sum(coalesce(actual,reserved)),0) FROM api_usage
                       WHERE (provider='deepseek' OR provider LIKE 'deepseek-%') AND day>=? AND day<?)<=?))
                ON CONFLICT(provider,operation) DO NOTHING
                """,provider,operation,day.toString(),maximum,provider,global?1:0,global?1:0,
                provider,day.toString(),daily-maximum,provider,month,end,monthly-maximum,
                global?1:0,day.toString(),totalDaily-maximum,month,end,totalMonthly-maximum)==1;
    }

    /** Верхняя граница в микро-USD, ставки за миллион токенов. */
    public static long maximumCost(long input, long output, long inputRate, long outputRate, int attempts) {
        if (input < 0 || output < 0 || inputRate < 0 || outputRate < 0 || attempts < 1)
            throw new IllegalArgumentException("Некорректная смета");
        long attempt = Math.addExact(Math.multiplyExact(input,inputRate), Math.multiplyExact(output,outputRate));
        return Math.multiplyExact(Math.ceilDiv(attempt,1_000_000L),attempts);
    }

    /** Только после сверки с выпиской провайдера. Сумма остаётся в расходах. */
    public boolean reconcile(String operation, long actual, String reference) {
        if (reference.isBlank()) throw new IllegalArgumentException("Нужна ссылка на сверку");
        return db.update("""
                INSERT INTO usage_reconciliation(provider,operation,actual,reference)
                SELECT provider,operation,actual,? FROM api_usage
                WHERE provider=? AND operation=? AND actual=? AND actual>reserved
                ON CONFLICT(provider,operation) DO NOTHING
                """,reference,provider,operation,actual)==1;
    }

    public void settle(String operation,long actual) {
        if (actual<0) throw new IllegalArgumentException();
        if (db.update("""
                UPDATE api_usage SET actual=? WHERE provider=? AND operation=? AND (actual IS NULL OR actual=?)
                """,actual,provider,operation,actual)!=1) {
            throw new IllegalStateException("Нет резерва или конфликт списания");
        }
    }
}

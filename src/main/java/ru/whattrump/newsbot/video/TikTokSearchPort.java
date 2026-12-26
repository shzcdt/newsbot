package ru.whattrump.newsbot.video;

import ru.whattrump.newsbot.ops.BudgetLedger;
import java.util.List;
import java.util.Objects;

/** Explicitly constructed in a test or a future, separately approved provider adapter. */
public final class TikTokSearchPort implements VideoProvider {
    public interface Client {
        Result search(String query,int limit,long maximumMicroUsd);
    }

    /** null usage means the definitive charge is unknown. */
    public record Result(List<Clip> metadata,Long actualMicroUsd) {}

    private final String run;
    private final Client client;
    private final BudgetLedger budget;
    private final long maximum;
    private final int limit;

    public TikTokSearchPort(String operationPrefix,Client client,BudgetLedger budget,long maximum,int limit) {
        if (operationPrefix.isBlank() || maximum<=0 || limit<1 || limit>20) throw new IllegalArgumentException();
        this.run=operationPrefix;
        this.client=Objects.requireNonNull(client);
        this.budget=Objects.requireNonNull(budget);
        this.maximum=maximum;
        this.limit=limit;
    }

    @Override public Source source() { return Source.TIKTOK; }

    @Override public List<Clip> search(String phrase) {
        if (phrase.isBlank() || phrase.length()>100 || phrase.contains("://"))
            throw new IllegalArgumentException("Expected a text query");
        String operation="tiktok/"+run+"/"+phrase;
        if (!budget.reserve(operation,maximum)) return List.of();
        Result result=client.search(phrase,limit,maximum);
        if (result.actualMicroUsd()==null) throw new IllegalStateException("Unknown charge");
        budget.settle(operation,result.actualMicroUsd());
        if (result.actualMicroUsd()>maximum) throw new IllegalStateException("Exceeded reserve");
        return result.metadata().stream().limit(limit).toList();
    }
}

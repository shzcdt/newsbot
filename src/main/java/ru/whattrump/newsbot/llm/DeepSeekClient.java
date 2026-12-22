package ru.whattrump.newsbot.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import ru.whattrump.newsbot.ops.BudgetLedger;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/** Клиент DeepSeek (OpenAI-совместимый API) */
@Component
public class DeepSeekClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);

    private final RestClient http;
    private final String key;
    private BudgetLedger legacyBudget;
    private long totalDaily;
    private long totalMonthly;

    @org.springframework.beans.factory.annotation.Autowired
    void configureBudgets(org.springframework.jdbc.core.JdbcTemplate db,
             @Value("${deepseek.total-daily-microusd:0}") long daily,
             @Value("${deepseek.total-monthly-microusd:0}") long monthly,
             @Value("${deepseek.legacy-daily-microusd:0}") long legacyDaily,
             @Value("${deepseek.legacy-monthly-microusd:0}") long legacyMonthly) {
        totalDaily=daily;
        totalMonthly=monthly;
        legacyBudget=new BudgetLedger(db,java.time.Clock.systemUTC(),"deepseek-legacy",legacyDaily,legacyMonthly);
    }

    public DeepSeekClient(@Value("${deepseek.api-key:}") String key,
                          @Value("${deepseek.base-url:https://api.deepseek.com}") String base,
                          @Value("${deepseek.model:deepseek-flash}") String model) {
        this.key = key;
        var httpClient=java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(java.net.http.HttpClient.Redirect.NEVER).build();
        var rf=new JdkClientHttpRequestFactory(httpClient);
        rf.setReadTimeout(Duration.ofSeconds(60));
        RestClient.Builder b = RestClient.builder().requestFactory(rf).baseUrl(base);
        if (key != null && !key.isBlank()) {
            b.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + key);
        }
        b.defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        this.http = b.build();
    }

    public boolean configured() {
        return key != null && !key.isBlank();
    }

    public String chat(String userPrompt) {
        try {
            return complete("legacy/"+java.util.UUID.randomUUID(),"",userPrompt,legacyBudget,1500,false);
        } catch (RuntimeException e) {
            log.warn("Вызов DeepSeek остановлен ({})",e.getClass().getSimpleName());
            return null;
        }
    }

    public String structuredRewrite(String system,String data) {
        return complete("rewrite-v2/"+java.util.UUID.randomUUID(),system,data,legacyBudget,1500,true);
    }

    public String structured(String operation,String system,String data,BudgetLedger budget,int maxOutput) {
        return complete(operation,system,data,budget,maxOutput,true);
    }

    private String complete(String operation,String system,String data,BudgetLedger budget,int maxOutput,boolean json) {
        if (!configured()) throw new IllegalStateException("Нет авторизации DeepSeek");
        if (json) system = "Верни ровно один объект json (JSON), без Markdown, комментариев и дополнительных полей.\n" + system;
        final long maxInput = 18_000L;
        if (maxOutput < 1 || maxOutput > 1800) throw new IllegalArgumentException("Лимит ответа");
        if ((system + data).getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1024 > maxInput)
            throw new IllegalArgumentException("Лимит входного контекста");
        long reserve = ru.whattrump.newsbot.ops.BudgetLedger.maximumCost(
                maxInput,maxOutput,300_000,1_200_000,1);
        if (budget==null || !budget.reserveDeepSeek(operation,reserve,totalDaily,totalMonthly))
            throw new IllegalStateException("Нет общего или модульного резерва");
        var payload=new java.util.LinkedHashMap<String,Object>();
        payload.put("model","deepseek-flash");
        payload.put("max_tokens",maxOutput);
        payload.put("thinking",Map.of("type","disabled"));
        payload.put("messages",json?List.of(new Msg("system",system),new Msg("user",data)):List.of(new Msg("user",data)));
        if (json) payload.put("response_format",Map.of("type","json_object"));
        var envelope=exchange(payload);
        if (envelope==null) throw new IllegalStateException("Нет ответа провайдера");
        var usage=envelope.path("usage");
        long input = count(usage,"prompt_tokens");
        long output = count(usage,"completion_tokens");
        long hit = usage.has("prompt_cache_hit_tokens") ? count(usage,"prompt_cache_hit_tokens") : 0;
        if (hit>input) throw new IllegalStateException("Некорректный счётчик кеша");
        long gross = Math.addExact(Math.addExact(Math.multiplyExact(input-hit,300_000),
                Math.multiplyExact(hit,6000)), Math.multiplyExact(output,1_200_000));
        long estimate = Math.ceilDiv(gross,1_000_000L);
        budget.settle(operation,estimate);
        if (input>maxInput || output>maxOutput || estimate>reserve)
            throw new IllegalStateException("Превышен резерв DeepSeek");
        var choice=envelope.path("choices").path(0);
        if (!"stop".equals(choice.path("finish_reason").asText()))
            throw new IllegalStateException("Незавершённый ответ");
        return choice.path("message").path("content").asText();
    }

    protected com.fasterxml.jackson.databind.JsonNode exchange(Map<String,Object> payload) {
        return http.post().uri("/chat/completions").body(payload).retrieve()
                .body(com.fasterxml.jackson.databind.JsonNode.class);
    }

    private long count(com.fasterxml.jackson.databind.JsonNode usage,String key) {
        var value=usage.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong()<0)
            throw new IllegalStateException("Нет подтверждённого usage");
        return value.asLong();
    }

    record Msg(String role, String content) {}
}

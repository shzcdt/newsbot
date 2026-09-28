package ru.whattrump.newsbot.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/** Клиент DeepSeek (OpenAI-совместимый API) */
@Component
public class DeepSeekClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);

    private final RestClient http;
    private final String key;
    private final String model;

    public DeepSeekClient(@Value("${deepseek.api-key:}") String key,
                          @Value("${deepseek.base-url:https://api.deepseek.com}") String base,
                          @Value("${deepseek.model:deepseek-chat}") String model) {
        this.key = key;
        this.model = model;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(10_000);
        rf.setReadTimeout(120_000);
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

    /** Текст ответа модели или null при ошибке. 2 попытки — сеть иногда моргает */
    public String chat(String userPrompt) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                ChatReq req = new ChatReq(model, List.of(new Msg("user", userPrompt)), 0.3);
                ChatResp resp = http.post().uri("/chat/completions").body(req).retrieve().body(ChatResp.class);
                if (resp != null && resp.choices() != null && !resp.choices().isEmpty()) {
                    return resp.choices().get(0).message().content();
                }
                log.warn("Пустой ответ DeepSeek (попытка {}/2)", attempt);
            } catch (Exception e) {
                log.warn("DeepSeek недоступен (попытка {}/2): {}", attempt, e.getMessage());
            }
            if (attempt < 2) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        return null;
    }

    record ChatReq(String model, List<Msg> messages, Double temperature) {}
    record Msg(String role, String content) {}
    record ChatResp(List<Choice> choices) {}
    record Choice(Msg message) {}
}

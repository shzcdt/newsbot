package ru.whattrump.newsbot.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/** Эмбеддинги через локальный Ollama (bge-m3). Включается флагом app.dedup.embeddings */
@Component
public class EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClient.class);

    private final RestClient http;
    private final String model;
    private final boolean enabled;

    public EmbeddingClient(@Value("${ollama.base-url:http://localhost:11434}") String base,
                           @Value("${ollama.embedding-model:bge-m3}") String model,
                           @Value("${app.dedup.embeddings:false}") boolean enabled) {
        this.http = RestClient.builder().baseUrl(base).build();
        this.model = model;
        this.enabled = enabled;
        if (enabled) {
            log.info("Эмбеддинги включены: {} на {}", model, base);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    /** Вектор или null (недоступно/выключено) */
    public float[] embed(String text) {
        if (!enabled || text == null || text.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> req = Map.of(
                    "model", model,
                    "input", text.substring(0, Math.min(4000, text.length())));
            EmbedResp resp = http.post().uri("/api/embed").body(req).retrieve().body(EmbedResp.class);
            if (resp != null && resp.embeddings() != null && !resp.embeddings().isEmpty()) {
                return resp.embeddings().get(0);
            }
        } catch (Exception e) {
            log.warn("Ollama недоступна: {}", e.getMessage());
        }
        return null;
    }

    record EmbedResp(List<float[]> embeddings) {}
}

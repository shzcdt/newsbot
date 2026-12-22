package ru.whattrump.newsbot.llm;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class StructuredOutput {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();

    private StructuredOutput() {}

    public record Assessment(long newsId, Map<String,Integer> scores, Map<String,String> reasons,
                             String recommendation, List<String> evidence) {}

    public static <T> T decode(String body, Class<T> type) {
        if (body == null || body.isBlank() || body.length() > 64000)
            throw new IllegalArgumentException("Пустой или слишком длинный ответ");
        try {
            T result = JSON.readValue(body,type);
            if (result == null) throw new IllegalArgumentException("Пустой объект");
            return result;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Ответ JSON: "+e.getClass().getSimpleName());
        }
    }

    public static String diagnostic(RuntimeException error) {
        if (error instanceof org.springframework.web.client.RestClientResponseException http) {
            String status="HTTP "+http.getStatusCode().value();
            try {
                var detail=JSON.readTree(http.getResponseBodyAsByteArray()).path("error");
                String reason=detail.path("message").asText("").toLowerCase(java.util.Locale.ROOT);
                for (String field:List.of("json_object","response_format","max_tokens","thinking","model"))
                    if (reason.contains(field)) return status+" / "+field;
            } catch (java.io.IOException | RuntimeException ignored) {
                // Не выводим тело ответа, заголовки и пользовательский текст.
            }
            return status;
        }
        String message=error.getMessage();
        if (message!=null && message.matches("Ответ JSON: [A-Za-z]+Exception")) return message;
        if ("Ответ не соответствует схеме оценки".equals(message)) return "Несоответствие полей оценки";
        return error.getClass().getSimpleName();
    }

    public static Assessment assessment(long expected, String body) {
        Assessment result = decode(body,Assessment.class);
        var fields = Set.of("style","formatability","topic","unusual","meme","importance");
        if (result.newsId()!=expected || !result.scores().keySet().equals(fields) ||
                !result.reasons().keySet().equals(fields) ||
                result.reasons().values().stream().anyMatch(x -> x==null || x.isBlank() || x.length()>500) ||
                result.scores().values().stream().anyMatch(x -> x==null || x<0 || x>100) ||
                !Set.of("pass","review","archive").contains(result.recommendation()) ||
                result.evidence().isEmpty() || result.evidence().stream().anyMatch(x -> !"source:1".equals(x))) {
            throw new IllegalArgumentException("Ответ не соответствует схеме оценки");
        }
        return result;
    }
}

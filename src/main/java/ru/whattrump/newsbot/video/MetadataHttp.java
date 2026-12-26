package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;

class MetadataHttp {
    static final class HttpFailure extends IllegalStateException {
        private final int status;
        private final String errorType;
        private final String safeMessage;

        HttpFailure(int status,String errorType,String safeMessage) {
            super("HTTP "+status+" "+errorType+": "+safeMessage);
            this.status=status;
            this.errorType=errorType;
            this.safeMessage=safeMessage;
        }
        int status(){return status;}
        String errorType(){return errorType;}
        String safeMessage(){return safeMessage;}
    }

    private final HttpClient client;
    private final ObjectMapper json = new ObjectMapper();

    MetadataHttp() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    MetadataHttp(HttpClient client) { this.client=client; }

    JsonNode request(String url,String header,String credential,Object body) {
        try {
            var builder=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
            if (header!=null) builder.header(header,credential);
            if (body!=null) builder.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
            try (var stream=response.body()) {
                if (response.statusCode()/100!=2) {
                    byte[] errorBody=stream.readNBytes(8193);
                    String type="upstream-error", message="No safe error details";
                    if (errorBody.length<=8192) try {
                        JsonNode root=json.readTree(errorBody);
                        JsonNode error=root.path("error");
                        type=safe(error.path("type").asText("upstream-error"),credential);
                        message=safe(error.path("message").asText(message),credential);
                    } catch (Exception ignored) { }
                    throw new HttpFailure(response.statusCode(),type,message);
                }
                byte[] bytes=stream.readNBytes(2_000_001);
                if (bytes.length>2_000_000) throw new IllegalStateException("Ответ слишком большой");
                return json.readTree(bytes);
            }
        } catch (HttpFailure failure) {
            throw failure;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Поиск прерван");
        } catch (Exception failure) {
            throw new IllegalStateException("Сбой получения метаданных");
        }
    }

    private static String safe(String value,String credential) {
        if (value==null || value.isBlank()) return "No safe error details";
        String safe=value;
        if (credential!=null && !credential.isBlank()) {
            safe=safe.replace(credential,"[redacted]");
            String bearer=credential.replaceFirst("(?i)^Bearer\\s+","");
            if (!bearer.equals(credential)) safe=safe.replace(bearer,"[redacted]");
        }
        safe=safe.replaceAll("https?://\\S+","[url]").replaceAll("[\\r\\n]"," ").strip();
        return safe.substring(0,Math.min(180,safe.length()));
    }
}

package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;

class MetadataHttp {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = new ObjectMapper();

    JsonNode request(String url,String header,String credential,Object body) {
        try {
            var builder=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                    .header(header,credential);
            if (body!=null) builder.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
            try (var stream=response.body()) {
                if (response.statusCode()/100!=2) throw new IllegalStateException("HTTP "+response.statusCode());
                byte[] bytes=stream.readNBytes(2_000_001);
                if (bytes.length>2_000_000) throw new IllegalStateException("Ответ слишком большой");
                return json.readTree(bytes);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Поиск прерван");
        } catch (Exception failure) {
            throw new IllegalStateException("Сбой получения метаданных");
        }
    }
}

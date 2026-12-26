package ru.whattrump.newsbot.video;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class MetadataHttpTest {
    @Test void preservesSafeHttp403TypeAndMessageWithoutCredentialOrRequestUrl() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/error",exchange->{
            byte[] body="""
                    {"error":{"type":"insufficient-permissions","message":"Insufficient permissions; Bearer fixture-secret https://private.example/path"}}
                    """
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(403,body.length);
            try(var out=exchange.getResponseBody()){out.write(body);}
        });
        server.start();
        try {
            var client=HttpClient.newHttpClient();
            var http=new MetadataHttp(client);
            var failure=assertThrows(MetadataHttp.HttpFailure.class,()->http.request(
                    "http://127.0.0.1:"+server.getAddress().getPort()+"/error?secret=query-value",
                    "Authorization","Bearer fixture-secret",null));
            assertEquals(403,failure.status());
            assertEquals("insufficient-permissions",failure.errorType());
            assertTrue(failure.safeMessage().contains("Insufficient permissions"));
            assertFalse(failure.getMessage().contains("fixture-secret"));
            assertFalse(failure.getMessage().contains("query-value"));
            assertFalse(failure.getMessage().contains("private.example"));
        } finally { server.stop(0); }
    }
}

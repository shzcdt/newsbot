package ru.whattrump.newsbot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.whattrump.newsbot.config.AppProperties;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AppProperties.class)
public class NewsBotApplication {

    public static void main(String[] args) {
        // JDK кэширует keep-alive соединения; при сетевых затыках это даёт «Read timed out»
        System.setProperty("http.keepAlive", "false");
        SpringApplication.run(NewsBotApplication.class, args);
    }
}

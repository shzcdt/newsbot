package ru.whattrump.newsbot.ops;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import static org.junit.jupiter.api.Assertions.*;

class SafeDefaultsTest {
    @Test void publicationAndPaidModulesDefaultClosed() {
        var yaml=new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        var props=yaml.getObject();
        assertEquals("false",props.getProperty("app.publish-enabled"));
        assertNotEquals("auto",props.getProperty("app.publish-mode"));
        assertEquals("false",props.getProperty("app.v2.tiktok-index-enabled"));
        assertEquals("false",props.getProperty("app.v2.tiktok-index-steadyfetch"));
        assertEquals("0",props.getProperty("app.v2.steadyfetch-daily-microusd"));
        assertEquals("0",props.getProperty("app.v2.steadyfetch-monthly-microusd"));
        assertNull(props.getProperty("deepseek.total-daily-microusd"));
        assertNull(props.getProperty("deepseek.total-monthly-microusd"));
    }
}

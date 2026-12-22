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
        assertNull(props.getProperty("deepseek.total-daily-microusd"));
        assertNull(props.getProperty("deepseek.total-monthly-microusd"));
    }
}

package ru.whattrump.newsbot.llm;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.video.AssociationV41;
import ru.whattrump.newsbot.ranking.NewsAssessment;
import static org.junit.jupiter.api.Assertions.*;

class PromptContractTest {
    @Test void examplesConformToProductionValidators() throws Exception {
        var field=NewsAssessment.class.getDeclaredField("SYSTEM");
        field.setAccessible(true);
        var prompt=(String)field.get(null);
        assertEquals(1,StructuredOutput.assessment(1,prompt.substring(prompt.indexOf('{'),prompt.lastIndexOf('}')+1)).newsId());
        try(var in=AssociationV41.class.getResourceAsStream("/prompts/association-v4.1.txt")) {
            String text=new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(3,AssociationV41.parse(text.substring(text.indexOf("{\"event\""))).ideas().size());
        }
    }

    @Test void safeDiagnostic() {
        var error=new org.springframework.web.client.RestClientResponseException("secret",400,"bad",null,
                "{\"error\":{\"message\":\"secret json_object\"}}".getBytes(),null);
        assertEquals("HTTP 400 / json_object",StructuredOutput.diagnostic(error));
    }
}

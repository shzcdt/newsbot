package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.llm.DeepSeekClient;
import ru.whattrump.newsbot.ops.BudgetLedger;
import java.util.List;
import java.util.Map;

@Service
public class AssociationGenerator {
    public static final String VERSION = "associations-v4.1";
    private static final String SYSTEM = loadPrompt();

    private static String loadPrompt() {
        try (var input = AssociationGenerator.class.getResourceAsStream("/prompts/association-v4.1.txt")) {
            return new String(java.util.Objects.requireNonNull(input).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
    private final DeepSeekClient deepSeek;
    private final ObjectMapper json;

    public AssociationGenerator(DeepSeekClient deepSeek, ObjectMapper json) {
        this.deepSeek=deepSeek;
        this.json=json;
    }

    public AssociationV41 generate(String operation,String headline,String text,
                                 String profileVersion,String profile,
                                 String patternsVersion,List<String> patterns,
                                 List<String> historicalExamples,BudgetLedger budget) {
        String data=json.valueToTree(Map.of("prompt",VERSION,"headline",headline,"news",text,
                "profile_version",profileVersion,"profile",profile,
                "patterns_version",patternsVersion,"patterns",List.copyOf(patterns),
                "rag",List.copyOf(historicalExamples))).toString();
        return AssociationV41.parse(deepSeek.structured(VERSION+"/"+operation,SYSTEM,data,budget,1800));
    }
}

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

    private static final String TIKTOK_GUIDE = """
            Дополнение для TikTok. Сохрани исходную JSON-схему, три идеи и все обязательные поля.
            Каждая идея описывает отдельную бытовую сценку. В ru дай 1–2 коротких запроса по 3–5 слов,
            с конкретным предметом или местом, действием и одним словом «юмор», «скетч» либо «реакция».
            В каждой фразе укажи бытовую сцену и русскоязычную форму: «русский скетч», «русская реакция»
            или «юмор на русском». Например: «очередь в поликлинике русский скетч»,
            «пассажир опоздал на поезд юмор на русском». Такую фразу мог бы написать автор русскоязычного ролика. Избегай формулировок заголовка, дат, названий городов
            и метафор без узнаваемой бытовой ситуации. Одну идею сделай простой широкой реакцией.
            Поле en всё равно заполни 1–2 фразами на английском. Для literal, humor, search, risks, reference и verdict
            используй типы и допустимые значения из исходной схемы.
            """;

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
                                 List<String> historicalExamples,BudgetLedger budget,boolean tikTok) {
        String data=json.valueToTree(Map.of("prompt",VERSION,"headline",headline,"news",text,
                "profile_version",profileVersion,"profile",profile,
                "patterns_version",patternsVersion,"patterns",List.copyOf(patterns),
                "rag",List.copyOf(historicalExamples))).toString();
        String instructions=tikTok ? SYSTEM+"\n"+TIKTOK_GUIDE : SYSTEM;
        return AssociationV41.parse(deepSeek.structured(VERSION+"/"+operation,instructions,data,budget,1800),tikTok);
    }
}

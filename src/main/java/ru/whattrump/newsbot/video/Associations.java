package ru.whattrump.newsbot.video;

import java.util.*;
import ru.whattrump.newsbot.llm.StructuredOutput;

public record Associations(String scene,String emotion,String contrast,String kind,
                           List<String> ru,List<String> en) {
    public static Associations parse(String json, String headline) {
        var value = StructuredOutput.decode(json,Associations.class);
        if (!Set.of("reaction","custom").contains(value.kind()) || value.scene().isBlank()
                || value.emotion().isBlank() || value.contrast().isBlank()) throw new IllegalArgumentException();
        return new Associations(value.scene(),value.emotion(),value.contrast(),value.kind(),
                clean(value.ru(),headline,"[а-яё]"),clean(value.en(),headline,"[a-z]"));
    }

    private static List<String> clean(List<String> queries,String headline,String letters) {
        var accepted = new LinkedHashSet<String>();
        for (String raw : queries) {
            if (raw==null || raw.length()>100 || raw.contains("://")) continue;
            String q=normalize(raw);
            if (q.matches(".*"+letters+".*") && !normalize(headline).contains(q)
                    && !q.contains(normalize(headline))) accepted.add(q);
            if (accepted.size()==3) break;
        }
        if (accepted.isEmpty()) throw new IllegalArgumentException("Нет допустимых фраз");
        return List.copyOf(accepted);
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }
}

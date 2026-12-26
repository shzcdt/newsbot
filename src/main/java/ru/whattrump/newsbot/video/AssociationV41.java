package ru.whattrump.newsbot.video;

import ru.whattrump.newsbot.llm.StructuredOutput;
import java.util.*;
import java.util.regex.Pattern;

public record AssociationV41(String event,String conflict,String emotion,String unusual,String scenario,List<Idea> ideas) {
    private static final Set<String> RISKS = Set.of("news","paraphrase","generic","no_scene","duplicate","emotion","inappropriate");
    private static final Set<String> GENERIC = Set.of("funny meme","funny reaction","reaction meme","смешной мем","смешная реакция");
    private static final Pattern NEWS = Pattern.compile("\\b(news|breaking|reportage|press conference|новости|репортаж\\w*|пресс конференци\\w*)\\b");
    private static final Pattern REACTION = Pattern.compile("\\b(meme|sketch|reaction|comedy|parody|мем\\w*|скетч\\w*|реакци\\w*|комеди\\w*)\\b");
    private static final Set<String> TIKTOK_GENRES = Set.of("юмор","скетч","реакция","пародия","комедия","мем",
            "русский","русская","русское","русском");

    public record Idea(String mechanism,String scene,String reference,String link,List<String> ru,List<String> en,
                       int literal,int humor,int search,List<String> risks,String verdict) {}

    public static AssociationV41 parse(String json) {
        return parse(json,false);
    }

    public static AssociationV41 parse(String json,boolean tikTok) {
        var result=StructuredOutput.decode(json,AssociationV41.class);
        if ((tikTok && result.ideas().size()>3)
                || (!tikTok && result.ideas().size()!=3))
            throw new IllegalArgumentException("Некорректное число идей");
        for (String value : List.of(result.event(),result.conflict(),result.emotion(),result.unusual(),result.scenario()))
            requireText(value);
        var valid=new ArrayList<Idea>();
        for (var idea : result.ideas()) {
            try {
                validateIdea(idea);
                valid.add(idea);
            } catch (IllegalArgumentException invalid) {
                if (!tikTok) throw invalid;
                org.slf4j.LoggerFactory.getLogger(AssociationV41.class)
                        .info("Steadyfetch: идея Flash пропущена ({})",invalid.getMessage());
            }
        }
        return new AssociationV41(result.event(),result.conflict(),result.emotion(),result.unusual(),
                result.scenario(),List.copyOf(valid));
    }

    private static void validateIdea(Idea idea) {
        if (idea==null) throw new IllegalArgumentException("Пустая идея");
        requireText(idea.scene());
        requireText(idea.mechanism());
        requireText(idea.link());
        if (!Set.of("hypothetical","cultural").contains(idea.reference()) ||
                !Set.of("keep","reject").contains(idea.verdict()) ||
                idea.risks().stream().anyMatch(x -> x==null || !RISKS.contains(x)))
            throw new IllegalArgumentException("Недопустимый атрибут идеи");
        for (int score : new int[]{idea.literal(),idea.humor(),idea.search()})
            if (score<0 || score>100) throw new IllegalArgumentException("Балл вне диапазона");
        validateQueries(idea.ru(),"[а-яё]");
        validateQueries(idea.en(),"[a-z]");
    }

    private static void validateQueries(List<String> queries,String letters) {
        if (queries.isEmpty() || queries.size()>2) throw new IllegalArgumentException("Размер списка запросов");
        for (String q : queries) {
            requireText(q);
            if (q.length()>100 || q.contains("://") || !Pattern.compile(letters).matcher(normalize(q)).find())
                throw new IllegalArgumentException("Некорректная поисковая фраза");
        }
    }

    public List<String> queries(String headline) {
        Set<String> used=new LinkedHashSet<>();
        List<Set<String>> seenScenes=new ArrayList<>();
        for (var idea : ideas.stream().sorted(Comparator.comparingInt(Idea::search).reversed()).toList()) {
            var scene=tokens(idea.scene());
            boolean duplicate=seenScenes.stream().anyMatch(previous -> similarity(scene,previous)>.7);
            seenScenes.add(scene);
            if (duplicate || scene.size()<4 || idea.literal()>=65 || idea.search()<50 ||
                    !idea.verdict().equals("keep") || !idea.risks().isEmpty()) continue;
            var phrases=new ArrayList<String>();
            for (var language : List.of(idea.ru(),idea.en())) {
                String candidate=language.stream().filter(q->usable(q,headline)).map(AssociationV41::normalize)
                        .filter(q->!used.contains(q)).findFirst().orElse(null);
                if (candidate!=null) phrases.add(candidate);
            }
            if (phrases.size()==2) used.addAll(phrases);
        }
        return List.copyOf(used);
    }

    public List<String> russianQueries(String headline) {
        var result = new LinkedHashSet<String>();
        for (var idea : ideas.stream().sorted(Comparator.comparingInt(Idea::search).reversed()).toList()) {
            if (!"keep".equals(idea.verdict()) || idea.literal() >= 65 || tokens(idea.scene()).size() < 4
                    || idea.risks().stream().anyMatch(risk -> !"generic".equals(risk))) continue;
            for (String phrase : idea.ru()) {
                String q = normalize(phrase);
                if (tokens(q).size() >= 2 && tokens(q).size() <= 7 && !GENERIC.contains(q)
                        && (REACTION.matcher(q).find() || (!NEWS.matcher(q).find() && !normalize(headline).contains(q)))) result.add(q);
            }
        }
        return result.stream().sorted(Comparator.comparingInt(q->tokens(q).size())).limit(5).toList();
    }

    List<String> tikTokQueries(String headline) {
        var scenes=ideas.stream()
                .filter(idea->"keep".equals(idea.verdict()) && idea.literal()<65 && tokens(idea.scene()).size()>=4)
                .filter(idea->idea.risks().stream().allMatch(risk->"generic".equals(risk)
                        || "paraphrase".equals(risk) && idea.literal()<=35))
                .sorted(Comparator.comparingInt(Idea::search).reversed())
                .map(idea->idea.ru().stream().map(AssociationV41::normalize)
                        .filter(q->usable(q,headline) && tokens(q).size()<=7)
                        .filter(q->!Collections.disjoint(tokens(q),TIKTOK_GENRES))
                        .distinct().toList())
                .filter(phrases->!phrases.isEmpty()).toList();
        var result=new LinkedHashSet<String>();
        for (var phrases:scenes) result.add(phrases.getFirst());
        for (var phrases:scenes) {
            if (result.size()>=4) break;
            if (phrases.size()>1) result.add(phrases.get(1));
        }
        return List.copyOf(result);
    }

    private static boolean usable(String query,String headline) {
        String q=normalize(query);
        if (tokens(q).size()<3 || GENERIC.contains(q)) return false;
        return REACTION.matcher(q).find() || (!NEWS.matcher(q).find() && !normalize(headline).contains(q)
                && tokens(q).stream().filter(tokens(headline)::contains).count() < tokens(q).size()*.7);
    }

    private static double similarity(Set<String> a,Set<String> b) {
        long common=a.stream().filter(b::contains).count();
        return a.isEmpty() && b.isEmpty() ? 1 : (double)common/(a.size()+b.size()-common);
    }

    private static Set<String> tokens(String text) {
        return new HashSet<>(List.of(normalize(text).split(" ")));
    }

    private static String normalize(String text) {
        return Objects.toString(text,"").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }

    private static void requireText(String value) {
        if (value==null || value.isBlank() || value.length()>500) throw new IllegalArgumentException("Некорректное поле");
    }
}

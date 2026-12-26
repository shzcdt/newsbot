package ru.whattrump.newsbot.ranking;

import java.util.Map;
import java.util.Set;

public final class Policies {
    private Policies() {}

    public record Policy(String id, Map<String,Integer> weights, int threshold) {
        public Policy {
            weights = Map.copyOf(weights);
            if (id == null || id.isBlank() || threshold < 0 || threshold > 100 ||
                    weights.values().stream().anyMatch(x -> x < 0 || x > 100) ||
                    weights.values().stream().mapToInt(Integer::intValue).sum() != 100) {
                throw new IllegalArgumentException("Недопустимая политика");
            }
        }

        public int hundredths(Map<String,Integer> scores) {
            if (!weights.keySet().equals(scores.keySet()) ||
                    scores.values().stream().anyMatch(x -> x == null || x < 0 || x > 100)) {
                throw new IllegalArgumentException("Недопустимая оценка");
            }
            return weights.entrySet().stream().mapToInt(e -> e.getValue()*scores.get(e.getKey())).sum();
        }

        public String route(Map<String,Integer> scores) {
            int delta = hundredths(scores) - threshold*100;
            return delta >= 0 ? "pass" : delta >= -500 ? "review" : "archive";
        }
    }

    public static final Policy NEWS1 = new Policy("news-v1", Map.of(
            "style",35,"meme",30,"unusual",15,"topic",15,"importance",5),75);
    public static final Policy NEWS2 = new Policy("news-v2", Map.of(
            "formatability",20,"meme",25,"unusual",15,"topic",30,"importance",10),75);
    public static final Policy VIDEO1 = new Policy("video-v1", Map.of(
            "association",35,"humor",30,"format",20,"practical",10,"popularity",5),70);
    public static final Policy VIDEO2 = new Policy("video-v2", Map.of(
            "association",30,"humor",25,"format",20,"emotion",10,"surprise",10,"practical",5),70);

    public static boolean topicGate(Set<String> allowed, Set<String> tags) {
        return allowed.isEmpty() || tags.stream().anyMatch(allowed::contains);
    }
}

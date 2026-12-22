package ru.whattrump.newsbot.video;

import ru.whattrump.newsbot.ranking.Policies;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import static ru.whattrump.newsbot.video.VideoProvider.*;

public final class VideoSelection {
    public record Limits(int phrases,int tiktok,int youtube,int pool,int options,int cooldownDays) {
        public Limits {
            if (phrases<0 || phrases>6 || tiktok<0 || tiktok>3 || youtube<0 || youtube>2 ||
                pool<1 || pool>20 || options<1 || options>3 || cooldownDays<0)
                throw new IllegalArgumentException("Лимиты поиска");
        }
    }

    public record Rating(double confidence, Map<String,Integer> scores) {}
    public record Pick(Source source, Clip clip, int score) {}
    private record Search(Source source, String query) {}
    private record Cached(Instant expiry,List<Clip> clips) {}
    private final Clock clock;
    private final Map<Search,Cached> cache = new LinkedHashMap<>();

    public VideoSelection(Clock clock) { this.clock=clock; }

    public record Metadata(Source source,Clip clip) {
        public String key() { return source.name()+"/"+clip.id(); }
    }

    public List<Metadata> collect(List<VideoProvider> providers,List<String> queries,Limits limits) {
        List<Metadata> candidates=new ArrayList<>();
        select(providers,queries,limits,Policies.VIDEO1,clip -> new Rating(0,Map.of(
                "association",0,"humor",0,"format",0,"practical",0,"popularity",0)),
                (source,clip) -> candidates.add(new Metadata(source,clip)),true);
        return List.copyOf(candidates);
    }

    /** Только метаданные. Адаптер с расходами обязан резервировать бюджет до сети. */
    public synchronized List<Pick> select(List<VideoProvider> providers, List<String> queries,
                                          Limits limits, Policies.Policy policy,
                                          Function<Clip,Rating> judge) {
        return select(providers,queries,limits,policy,judge,(source,clip)->{},false);
    }

    public List<Pick> discover(List<VideoProvider> providers,List<String> queries,Limits limits,
                               Policies.Policy policy,Function<Clip,Rating> judge) {
        return select(providers,queries,limits,policy,judge,(source,clip)->{},true);
    }

    private synchronized List<Pick> select(List<VideoProvider> providers,List<String> queries,Limits limits,
                                           Policies.Policy policy,Function<Clip,Rating> judge,
                                           java.util.function.BiConsumer<Source,Clip> observe,boolean discover) {
        Instant now = clock.instant();
        var seen = new HashSet<String>();
        var hashes = new HashSet<String>();
        var picks = new ArrayList<Pick>();
        var phrases = queries.stream().map(String::strip).filter(s -> !s.isEmpty()).distinct()
                .limit(limits.phrases()).toList();
        var used = EnumSet.noneOf(Source.class);
        int evaluated = 0;
        var ordered = providers.stream().filter(p -> switch (p.source()) {
            case LIBRARY -> !phrases.isEmpty();
            case TIKTOK -> limits.tiktok() > 0;
            case YOUTUBE -> limits.youtube() > 0;
        }).sorted(Comparator.comparing(VideoProvider::source)).toList();
        int remainingSources = (int) ordered.stream().map(VideoProvider::source).distinct().count();
        outer: for (VideoProvider provider : ordered) {
            Source source = provider.source();
            if (!used.add(source)) continue;
            int sourceBudget = Math.ceilDiv(limits.pool()-evaluated, remainingSources--);
            int attempts = switch(source) {
                case LIBRARY -> phrases.size();
                case TIKTOK -> limits.tiktok();
                case YOUTUBE -> limits.youtube();
            };
            attempts = Math.min(attempts, phrases.size());
            for (String phrase : phrases) {
                if (attempts <= 0 || sourceBudget <= 0) break;
                int queryBudget = Math.ceilDiv(sourceBudget, attempts--);
                var search = new Search(source, phrase);
                var result = cache.get(search);
                if (source==Source.LIBRARY || result==null || !result.expiry().isAfter(now)) {
                    List<Clip> clips;
                    try {
                        clips = provider.search(phrase).stream().limit(limits.pool()).toList();
                    } catch (IllegalStateException unavailable) {
                        break;
                    }
                    result = new Cached(now.plus(Duration.ofHours(clips.isEmpty()?1:24)),clips);
                    if (source!=Source.LIBRARY) {
                        if (cache.size()>=256) cache.remove(cache.keySet().iterator().next());
                        cache.put(search,result);
                    }
                }
                for (Clip clip : result.clips()) {
                    if (((!discover || source==Source.LIBRARY) &&
                            (clip.rightsUntil()==null || !clip.rightsUntil().isAfter(now))) ||
                        clip.lastUse()!=null && clip.lastUse().plus(Duration.ofDays(limits.cooldownDays())).isAfter(now) ||
                        clip.seconds()<3 || clip.seconds()>VideoProvider.MAX_DURATION_SECONDS || clip.caption()==null || clip.caption().isBlank() ||
                        !seen.add(source+"/"+clip.id()) || clip.hash()!=null && !hashes.add(clip.hash())) continue;
                    observe.accept(source,clip);
                    Rating rating = judge.apply(clip);
                    int score = policy.hundredths(rating.scores());
                    if (rating.confidence()>=.6 && rating.confidence()<=1 && score>=policy.threshold()*100)
                        picks.add(new Pick(source,clip,score));
                    sourceBudget--;
                    if (++evaluated>=limits.pool()) break outer;
                    if (--queryBudget == 0) break;
                }
                if (picks.size()>=Math.min(2,limits.options())) break outer;
            }
        }
        return picks.stream().sorted(Comparator.comparingInt(Pick::score).reversed()
                .thenComparing(p -> p.clip().id())).limit(limits.options()).toList();
    }
}

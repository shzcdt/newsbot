package ru.whattrump.newsbot.video;

import java.util.*;
import java.util.regex.Pattern;

final class YouTubeShortlist {
    private static final Pattern MEME = Pattern.compile("мем|скетч|прикол|рофл|пароди|meme|sketch|parody|comedy|funny");
    private static final Pattern NOISE = Pattern.compile("инструкци|лайфхак|штраф|новые правила|обзор|в шапке профиля|tutorial|review|explained|новост|как самому|бесплатно");
    private static final Pattern OFF_TOPIC = Pattern.compile("roblox|mrbeast|3d.?принтер|3d.?печать|asmr|chickengun");
    record Entry(VideoSelection.Metadata row, String query, int direction, int score) {}

    static List<Entry> select(Map<String,List<VideoSelection.Metadata>> results, String headline) {
        Set<String> topic=words(headline);
        var distinct=new LinkedHashMap<String,Entry>();
        for (var result:results.entrySet()) {
            String query=result.getKey();
            var terms=words(query);
            terms.removeIf(x -> MEME.matcher(x).find());
            long direct=terms.stream().filter(topic::contains).count();
            int direction=direct>=2 ? 0 : direct==1 ? 1 : 2;
            for (var row:result.getValue()) {
                String caption=row.clip().caption().toLowerCase(Locale.ROOT);
                int score=(int)words(caption).stream().filter(terms::contains).count()*2;
                if (MEME.matcher(caption).find()) score+=3;
                score-=Math.min(6,(int)NOISE.matcher(caption).results().count()*2);
                if (OFF_TOPIC.matcher(caption).find()) score-=4;
                var entry=new Entry(row,query,direction,score);
                distinct.merge(row.key(),entry,(a,b)->a.score()>=b.score()?a:b);
            }
        }
        var sorted=distinct.values().stream().sorted(Comparator.comparingInt(Entry::score).reversed()
                .thenComparing(e -> !e.row().clip().caption().matches("(?s).*\\nAudio metadata: ru(?:-[a-zA-Z]+)?$"))).toList();
        var out=new ArrayList<Entry>();
        var names=new HashSet<String>();
        for (int direction=0;direction<3;direction++) {
            int group=direction;
            sorted.stream().filter(e->e.direction()==group && e.score()>=3)
                    .filter(e->names.add(title(e))).findFirst().ifPresent(out::add);
        }
        for (var entry:sorted) {
            if (out.size()==12) break;
            if (names.add(title(entry))) out.add(entry);
        }
        return List.copyOf(out);
    }

    private static String title(Entry entry) {
        return entry.row().clip().caption().split("\\R",2)[0].toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }

    private static Set<String> words(String value) {
        return new HashSet<>(Arrays.asList(value.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
    }
}

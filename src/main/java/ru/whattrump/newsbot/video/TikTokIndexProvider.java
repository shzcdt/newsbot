package ru.whattrump.newsbot.video;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class TikTokIndexProvider implements VideoProvider {
    private static final Pattern URL=Pattern.compile("https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/([0-9]{5,24})");
    private final String python;
    private final String script;

    TikTokIndexProvider(String python,String script) {
        this.python=python;
        this.script=script;
    }

    public Source source() { return Source.TIKTOK; }

    @Override public List<Clip> search(String phrase) {
        if (phrase.isBlank() || phrase.length()>120) return List.of();
        return readResults("search",phrase);
    }

    List<Clip> inspect(List<Clip> candidates) {
        var byUrl=new java.util.LinkedHashMap<String,Clip>();
        candidates.stream().filter(ApprovedTikTok::sourceMatchesClip).limit(10)
                .forEach(clip->byUrl.putIfAbsent(clip.caption().split(" ",2)[0],clip));
        if (byUrl.isEmpty()) return List.of();

        var args=new ArrayList<>(List.of("inspect"));
        args.addAll(byUrl.keySet());
        var inspected=new ArrayList<Clip>();
        for (var clip:readResults(args.toArray(String[]::new))) {
            var parts=clip.caption().split(" ",2);
            var original=byUrl.get(parts[0]);
            if (original==null) continue;
            String metadata=original.caption().substring(parts[0].length());
            inspected.add(new Clip(clip.id(),parts[0]+" Речь: "+parts[1]+" "+metadata,clip.seconds(),
                    original.views(),null,null,null,null,true));
        }
        return List.copyOf(inspected);
    }

    private List<Clip> readResults(String... args) {
        try {
            var json=new ObjectMapper().readTree(run(65,args));
            var clips=new ArrayList<Clip>();
            if (!json.isArray() || json.size()>8) return List.of();
            for (var item:json) {
                var url=item.path("url").asText();
                var id=URL.matcher(url);
                String evidence=item.path("speech").asText().strip();
                int seconds=item.path("seconds").asInt();
                if (id.matches() && seconds>=3 && seconds<=60 && item.path("downloadEnabled").asBoolean()
                        && evidence.codePoints().filter(c->c>=0x410 && c<=0x44f).count()>=10 && evidence.length()<=600) {
                    clips.add(new Clip(id.group(1),url+" "+evidence,seconds,null,null,null,null,null,true));
                }
            }
            return List.copyOf(clips);
        } catch (IOException failure) {
            return List.of();
        }
    }

    void download(Clip clip,Path output) throws IOException {
        if (!ApprovedTikTok.sourceMatchesClip(clip) || !clip.downloadEnabled())
            throw new IOException("Недопустимый TikTok-кандидат");
        run(95,"download",clip.caption().split(" ",2)[0],output.toAbsolutePath().toString());
    }

    private byte[] run(int timeout,String... args) throws IOException {
        var command=new ArrayList<>(List.of(python,"-I",script));
        command.addAll(List.of(args));
        var result=Files.createTempFile("tiktok-index-",".json");
        Process process=null;
        try {
            var builder=new ProcessBuilder(command).redirectOutput(result.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().keySet().removeIf(k->!List.of("PATH","LANG","LC_ALL","SSL_CERT_FILE","HTTPS_PROXY","HTTP_PROXY","NO_PROXY").contains(k));
            process=builder.start();
            if (!process.waitFor(timeout,TimeUnit.SECONDS) || process.exitValue()!=0 || Files.size(result)>65536)
                throw new IOException("Процесс TikTok не завершил операцию");
            return Files.readAllBytes(result);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Операция TikTok прервана");
        } finally {
            if (process!=null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            Files.deleteIfExists(result);
        }
    }
}

package ru.whattrump.newsbot.video;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.store.MediaSnapshot;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@Service
public class VerifiedVideo {
    @FunctionalInterface public interface Probe { boolean accepts(byte[] bytes,int expectedSeconds) throws IOException; }
    private final Path directory;

    public VerifiedVideo(@Value("${app.v2.approved-media-directory:}") String directory) {
        this.directory=directory.isBlank()?null:Path.of(directory);
    }

    @Value("${app.v2.tiktok-download:false}") private boolean download;

    void ensureTikTok(VideoProvider.Clip clip) throws IOException {
        if (download && directory!=null)
            ApprovedTikTok.cache(clip,directory,ApprovedTikTok::fetch,this::probe);
    }

    public MediaSnapshot load(String hash,int seconds) throws IOException {
        if (directory==null) throw new IOException("Хранилище разрешённого видео выключено");
        if (hash==null || !hash.matches("[a-f0-9]{64}")) throw new IOException("Требуется SHA-256");
        var snapshot=MediaSnapshot.captureVideo(directory.resolve(hash+".mp4"));
        return verify(snapshot,hash,seconds,this::probe);
    }

    static MediaSnapshot verify(MediaSnapshot snapshot,String hash,int seconds,Probe probe) throws IOException {
        if (seconds<3 || seconds>VideoProvider.MAX_DURATION_SECONDS || !snapshot.sha256().equals(hash) ||
                !probe.accepts(snapshot.payload(),seconds)) throw new IOException("Медиа не прошло проверку");
        return snapshot;
    }

    private boolean probe(byte[] bytes,int seconds) throws IOException {
        var process=new ProcessBuilder("ffprobe","-v","error","-protocol_whitelist","pipe","-f","mov",
                "-select_streams","v:0","-show_entries","stream=codec_name,duration",
                "-of","csv=p=0","-i","pipe:0").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var writer=pool.submit(()->{try(var input=process.getOutputStream()) { input.write(bytes); }
                return null;});
            try {
                if (!process.waitFor(10,TimeUnit.SECONDS)) return false;
                writer.get(1,TimeUnit.SECONDS);
                String result=new String(process.getInputStream().readNBytes(256),java.nio.charset.StandardCharsets.UTF_8).strip();
                var fields=result.split(",");
                if (process.exitValue()!=0 || fields.length!=2 || !"h264".equals(fields[0])) return false;
                double actual=Double.parseDouble(fields[1]);
                return Double.isFinite(actual) && actual>=3 && actual<=VideoProvider.MAX_DURATION_SECONDS && Math.abs(actual-seconds)<=2;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | NumberFormatException e) {
                return false;
            } finally { process.destroyForcibly(); }
        }
    }
}

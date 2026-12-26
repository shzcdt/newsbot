package ru.whattrump.newsbot.video;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.store.MediaSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Service
public class VerifiedVideo {
    @FunctionalInterface public interface Probe { boolean accepts(byte[] bytes,int expectedSeconds) throws IOException; }
    @FunctionalInterface interface DirectDownloader { void fetch(String url,Path output) throws IOException; }
    public record Acquired(String hash,int seconds,long bytes,Instant previewUntil) {}
    private final Path directory;
    private final boolean download;
    private final boolean preview;
    private final boolean youtubeDownload;
    private final DirectDownloader directDownloader;
    private final Probe probe;

    @Autowired
    public VerifiedVideo(@Value("${app.v2.approved-media-directory:}") String directory,
                         @Value("${app.v2.tiktok-download:false}") boolean download,
                         @Value("${app.v2.tiktok-editor-preview:false}") boolean preview,
                         @Value("${app.v2.youtube-download-permitted:false}") boolean youtubeDownload) {
        this(directory,download,preview,youtubeDownload,ApprovedTikTok::fetchDirect,null);
    }

    public VerifiedVideo(String directory) {
        this(directory,false,false,false,ApprovedTikTok::fetchDirect,null);
    }

    VerifiedVideo(String directory,boolean download,boolean preview,boolean youtubeDownload,
                  DirectDownloader directDownloader,Probe probe) {
        this.directory=directory.isBlank()?null:Path.of(directory);
        this.download=download;
        this.preview=preview;
        this.youtubeDownload=youtubeDownload;
        this.directDownloader=directDownloader;
        this.probe=probe==null?this::probe:probe;
    }

    void ensureTikTok(VideoProvider.Clip clip) throws IOException {
        if (download && directory!=null)
            ApprovedTikTok.cache(clip,directory,ApprovedTikTok::fetch,this::probe);
    }

    public Acquired acquireTikTok(VideoProvider.Clip clip) throws IOException {
        if (!download) throw new IOException("TikTok file download is disabled by policy");
        if (!preview) throw new IOException("TikTok editor preview is disabled by policy");
        if (directory==null) throw new IOException("Approved media directory is not configured");
        if (!ApprovedTikTok.sourceMatchesClip(clip) || !clip.downloadEnabled())
            throw new IOException("Provider source identity mismatch or downloadEnabled=false/unknown");
        if (!directTikTokUrl(clip.downloadUrl())) throw new IOException("Missing/invalid direct downloadUrl; playback URL is not accepted");
        Files.createDirectories(directory);
        Path temp=Files.createTempDirectory(directory,".incoming-");
        try {
            Path file=temp.resolve("download.mp4");
            directDownloader.fetch(clip.downloadUrl(),file);
            return store(file,clip.seconds());
        } finally { removeTemp(temp); }
    }

    Acquired acquireIndexedTikTok(VideoProvider.Clip clip,TikTokIndexProvider provider) throws IOException {
        if (!download || !preview || directory==null)
            throw new IOException("Предпросмотр TikTok отключён");
        Files.createDirectories(directory);
        Path temp=Files.createTempDirectory(directory,".index-incoming-");
        try {
            Path file=temp.resolve("download.mp4");
            provider.download(clip,file);
            return store(file,clip.seconds());
        } finally { removeTemp(temp); }
    }

    Acquired acquireApifyTikTok(VideoProvider.Clip clip,byte[] payload,String mimeType,String expectedSha256,
                                 long expectedBytes,int seconds) throws IOException {
        if (!download || !preview) throw new IOException("TikTok file download/editor preview is disabled by policy");
        if (directory==null) throw new IOException("Approved media directory is not configured");
        if (!ApprovedTikTok.sourceMatchesClip(clip) || !clip.downloadEnabled()
                || clip.caption()==null || !clip.caption().contains("ScrapingMonkey author=@"))
            throw new IOException("TikTok provider permission or source identity is not verified");
        if (!"video/mp4".equalsIgnoreCase(mimeType)) throw new IOException("Apify file MIME type is not video/mp4");
        if (payload==null || expectedBytes<1 || expectedBytes>45L*1024*1024 || payload.length!=expectedBytes)
            throw new IOException("Apify MP4 size metadata mismatch");
        var snapshot=new MediaSnapshot("video",payload);
        if (expectedSha256==null || !expectedSha256.matches("[a-f0-9]{64}")
                || !snapshot.sha256().equals(expectedSha256)) throw new IOException("Apify MP4 SHA-256 mismatch");
        Files.createDirectories(directory);
        Path temp=Files.createTempDirectory(directory,".apify-incoming-");
        try {
            Path file=temp.resolve("download.mp4");
            Files.write(file,snapshot.payload());
            return store(file,seconds);
        } finally { removeTemp(temp); }
    }

    public Acquired acquireYouTube(VideoProvider.Clip clip,VideoFinder finder) throws IOException {
        if (!preview) throw new IOException("YouTube editor preview is disabled by policy");
        if (!youtubeDownload) throw new IOException("YouTube file acquisition is disabled by policy");
        if (directory==null) throw new IOException("Approved media directory is not configured");
        if (clip==null || !clip.id().matches("[A-Za-z0-9_-]{11}")) throw new IOException("Invalid YouTube video ID");
        Files.createDirectories(directory);
        Path downloaded=finder.downloadById(clip.id());
        if (downloaded==null) throw new IOException("YouTube downloader returned no file");
        try { return store(downloaded,clip.seconds()); }
        finally { Files.deleteIfExists(downloaded); }
    }

    private Acquired store(Path file,int seconds) throws IOException {
        var snapshot=MediaSnapshot.captureVideo(file);
        if (seconds<3 || seconds>VideoProvider.MAX_DURATION_SECONDS || !probe.accepts(snapshot.payload(),seconds))
            throw new IOException("MP4 не прошёл проверку формата/длительности");
        String hash=snapshot.sha256();
        Path target=directory.resolve(hash+".mp4");
        if (Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            var old=MediaSnapshot.captureVideo(target);
            if (!old.sha256().equals(hash) || !probe.accepts(old.payload(),seconds))
                throw new IOException("Кешированный MP4 не прошёл проверку");
            return new Acquired(hash,seconds,old.payload().length,Instant.now().plusSeconds(86400));
        }
        Files.move(file,target,StandardCopyOption.ATOMIC_MOVE);
        return new Acquired(hash,seconds,snapshot.payload().length,Instant.now().plusSeconds(86400));
    }

    private static boolean directTikTokUrl(String value) {
        if (value==null || value.length()>4096) return false;
        try {
            var uri=java.net.URI.create(value);
            String host=uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host!=null &&
                    (host.equals("v16-webapp.tiktok.com") || host.equals("v16-webapp-prime.us.tiktok.com") ||
                            host.endsWith(".tiktokcdn.com")) &&
                    uri.getUserInfo()==null && uri.getFragment()==null;
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private static void removeTemp(Path temp) {
        try (var files=Files.list(temp)) { for (Path path:files.toList()) Files.deleteIfExists(path); }
        catch (IOException ignored) { }
        try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
    }

    public MediaSnapshot load(String hash,int seconds) throws IOException {
        if (directory==null) throw new IOException("Хранилище разрешённого видео выключено");
        if (hash==null || !hash.matches("[a-f0-9]{64}")) throw new IOException("Требуется SHA-256");
        var snapshot=MediaSnapshot.captureVideo(directory.resolve(hash+".mp4"));
        return verify(snapshot,hash,seconds,probe);
    }

    static MediaSnapshot verify(MediaSnapshot snapshot,String hash,int seconds,Probe probe) throws IOException {
        if (seconds<3 || seconds>VideoProvider.MAX_DURATION_SECONDS || !snapshot.sha256().equals(hash) ||
                !probe.accepts(snapshot.payload(),seconds)) throw new IOException("Медиа не прошло проверку");
        return snapshot;
    }

    private boolean probe(byte[] bytes,int seconds) throws IOException {
        Path input=Files.createTempFile("newsbot-probe-",".mp4");
        Process process=null;
        try {
            Files.write(input,bytes);
            process=new ProcessBuilder("ffprobe","-v","error","-protocol_whitelist","file","-f","mov",
                    "-select_streams","v:0","-show_entries","stream=codec_name,duration",
                    "-of","csv=p=0",input.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(10,TimeUnit.SECONDS) || process.exitValue()!=0) return false;
            var fields=new String(process.getInputStream().readNBytes(256),
                    java.nio.charset.StandardCharsets.UTF_8).strip().split(",");
            if (fields.length!=2 || !"h264".equals(fields[0])) return false;
            double actual=Double.parseDouble(fields[1]);
            return Double.isFinite(actual) && actual>=3 && actual<=VideoProvider.MAX_DURATION_SECONDS
                    && Math.abs(actual-seconds)<=2;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        } catch (NumberFormatException invalid) {
            return false;
        } finally {
            if (process!=null && process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(input);
        }
    }
}

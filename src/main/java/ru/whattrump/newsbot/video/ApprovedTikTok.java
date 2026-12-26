package ru.whattrump.newsbot.video;

import java.io.IOException;
import java.nio.file.*;
import ru.whattrump.newsbot.store.MediaSnapshot;

/** Only called after a current rights record with an exact external ID has been found. */
final class ApprovedTikTok {
    @FunctionalInterface interface Download { void fetch(String url, Path output) throws IOException; }

    static void cache(VideoProvider.Clip clip, Path directory, Download download,
                      VerifiedVideo.Probe probe) throws IOException {
        String url=clip.downloadUrl();
        if (!sourceMatchesClip(clip) || !clip.downloadEnabled() || !directUrl(url) ||
                clip.hash()==null || !clip.hash().matches("[a-f0-9]{64}"))
            throw new IOException("Недопустимый источник");
        Files.createDirectories(directory);
        Path target=directory.resolve(clip.hash()+".mp4");
        if (Files.exists(target,LinkOption.NOFOLLOW_LINKS)) return;
        Path temp=Files.createTempDirectory(directory,".pending-");
        try {
            Path file=temp.resolve("clip.mp4");
            download.fetch(url,file);
            var snapshot=MediaSnapshot.captureVideo(file);
            VerifiedVideo.verify(snapshot,clip.hash(),clip.seconds(),probe);
            Files.move(file,target,StandardCopyOption.ATOMIC_MOVE);
        } finally {
            try (var files=Files.list(temp)) {
                for (Path file:files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(temp);
        }
    }

    static void fetch(String url,Path file) throws IOException {
        fetchDirect(url,file);
    }

    static boolean directUrl(String value) {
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

    static boolean sourceMatchesClip(VideoProvider.Clip clip) {
        if (clip==null || !clip.id().matches("[0-9]{5,24}")) return false;
        String source=clip.caption()==null?"":clip.caption().split(" ",2)[0];
        return source.matches("https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/"+clip.id());
    }

    static void fetchDirect(String url,Path file) throws IOException {
        if (!directUrl(url)) throw new IOException("Нужен прямой HTTPS downloadUrl TikTok");
        var client=java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                .connectTimeout(java.time.Duration.ofSeconds(8)).build();
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(java.time.Duration.ofSeconds(35)).GET().build();
        try {
            var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode()!=200) {
                response.body().close();
                throw new IOException("Direct MP4 response was HTTP "+response.statusCode());
            }
            long declared=response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (declared>45L*1024*1024) {
                response.body().close();
                throw new IOException("MP4 exceeds size limit");
            }
            try (var input=response.body(); var output=Files.newOutputStream(file)) {
                byte[] buffer=new byte[8192];
                long total=0;
                int count;
                while ((count=input.read(buffer))!=-1) {
                    total+=count;
                    if (total>45L*1024*1024) throw new IOException("MP4 exceeds size limit");
                    output.write(buffer,0,count);
                }
                if (total==0) throw new IOException("Empty MP4 response");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("TikTok download interrupted",interrupted);
        }
    }

}

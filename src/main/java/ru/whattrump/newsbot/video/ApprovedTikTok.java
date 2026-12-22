package ru.whattrump.newsbot.video;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import ru.whattrump.newsbot.store.MediaSnapshot;

/** Only called after a current rights record with an exact external ID has been found. */
final class ApprovedTikTok {
    @FunctionalInterface interface Download { void fetch(String url, Path output) throws IOException; }

    static void cache(VideoProvider.Clip clip, Path directory, Download download,
                      VerifiedVideo.Probe probe) throws IOException {
        String url=clip.caption().split(" ",2)[0];
        if (!clip.id().matches("[0-9]{5,24}") ||
                !url.matches("https://www[.]tiktok[.]com/@[A-Za-z0-9_.]{1,32}/video/"+clip.id()) ||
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
        var builder=new ProcessBuilder("yt-dlp","--ignore-config","--no-playlist","--no-part",
                "--no-cache-dir","--max-filesize","45M","--socket-timeout","8","--retries","0",
                "--extractor-retries","0","--fragment-retries","0","-f","best[ext=mp4][protocol=https]",
                "-o",file.toAbsolutePath().toString(),"--",url)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().retainAll(java.util.Set.of("PATH","HTTP_PROXY","HTTPS_PROXY","NO_PROXY","LANG"));
        var process=builder.start();
        try {
            if (!process.waitFor(35,TimeUnit.SECONDS) || process.exitValue()!=0)
                throw new IOException("Ролик недоступен");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

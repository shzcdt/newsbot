package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import ru.whattrump.newsbot.store.MediaSnapshot;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class VerifiedVideoTest {
    @Test void verifiesTheSameBytesThatAreSent() throws Exception {
        byte[] source={1,2,3};
        var snapshot=new MediaSnapshot("video",source);
        var accepted=VerifiedVideo.verify(snapshot,snapshot.sha256(),15,(bytes,seconds)-> {
            assertArrayEquals(source,bytes);
            bytes[0]=0;
            return seconds==15;
        });
        assertArrayEquals(source,accepted.payload());
        assertThrows(IOException.class,()->VerifiedVideo.verify(snapshot,"wrong",15,(bytes,seconds)->true));
        assertThrows(IOException.class,()->VerifiedVideo.verify(snapshot,snapshot.sha256(),201,(bytes,seconds)->true));
        assertThrows(IOException.class,()->VerifiedVideo.verify(snapshot,snapshot.sha256(),15,(bytes,seconds)->false));
    }

    @Test void newTikTokBytesAreDownloadedValidatedHashedAndStored(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        byte[] mp4Fixture={0,0,0,24,'f','t','y','p',1,2,3,4};
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var loader=new VerifiedVideo(dir.toString(),true,true,false,(url,path)->{
            calls.incrementAndGet();
            assertEquals("https://v16-webapp.tiktok.com/download.mp4?token=fixture",url);
            java.nio.file.Files.write(path,mp4Fixture);
        },(bytes,seconds)->seconds==12 && java.util.Arrays.equals(bytes,mp4Fixture));
        var clip=new VideoProvider.Clip("123456","https://www.tiktok.com/@demo/video/123456",12,null,
                null,null,null,"https://v16-webapp.tiktok.com/download.mp4?token=fixture",true);
        var acquired=loader.acquireTikTok(clip);
        assertEquals(new MediaSnapshot("video",mp4Fixture).sha256(),acquired.hash());
        assertEquals(mp4Fixture.length,acquired.bytes());
        assertTrue(java.nio.file.Files.isRegularFile(dir.resolve(acquired.hash()+".mp4")));
        assertEquals(acquired.hash(),loader.load(acquired.hash(),12).sha256());
        assertEquals(1,calls.get());

        var disabled=new VideoProvider.Clip("123457",clip.caption(),12,null,null,null,null,clip.downloadUrl(),false);
        assertThrows(IOException.class,()->loader.acquireTikTok(disabled));
        var noUrl=new VideoProvider.Clip("123458",clip.caption(),12,null,null,null,null,null,true);
        assertThrows(IOException.class,()->loader.acquireTikTok(noUrl));
        assertEquals(1,calls.get());
    }

    @Test void acceptsPrimeTikTokHostOnlyForDirectHttpsDownload() throws Exception {
        byte[] bytes={0,0,0,24,'f','t','y','p',1,2,3,4};
        var loader=new VerifiedVideo(java.nio.file.Files.createTempDirectory("prime-cdn-test").toString(),true,true,false,
                (url,path)->java.nio.file.Files.write(path,bytes),(payload,seconds)->seconds==12);
        var clip=new VideoProvider.Clip("123456","https://www.tiktok.com/@demo/video/123456",12,null,null,null,null,
                "https://v16-webapp-prime.us.tiktok.com/video/file.mp4?sig=fixture",true);
        assertEquals(new ru.whattrump.newsbot.store.MediaSnapshot("video",bytes).sha256(),loader.acquireTikTok(clip).hash());
        var lookalike=new VideoProvider.Clip("123457","https://www.tiktok.com/@demo/video/123457",12,null,null,null,null,
                "https://v16-webapp-prime.us.tiktok.com.attacker.example/file.mp4",true);
        assertThrows(java.io.IOException.class,()->loader.acquireTikTok(lookalike));
    }

    @Test void youtubeFallbackCanAcquireAFileOnlyWhenOwnerPolicyIsEnabled(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        byte[] bytes={0,0,0,24,'f','t','y','p',5,6,7,8};
        var finder=new VideoFinder(null) {
            @Override public java.nio.file.Path downloadById(String id) {
                assertEquals("abcdefghijk",id);
                var file=dir.resolve("from-youtube.mp4");
                try { java.nio.file.Files.write(file,bytes); }
                catch (IOException failure) { throw new IllegalStateException(failure); }
                return file;
            }
        };
        var loader=new VerifiedVideo(dir.resolve("approved").toString(),false,true,true,
                (url,path)->fail("YouTube must use the authorized yt-dlp adapter"),(payload,seconds)->seconds==12);
        var clip=new VideoProvider.Clip("abcdefghijk","reaction",12,null,null,null,null);
        var acquired=loader.acquireYouTube(clip,finder);
        assertEquals(new MediaSnapshot("video",bytes).sha256(),acquired.hash());
        assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("approved").resolve(acquired.hash()+".mp4")));
    }

    @Test void realProbeOnGeneratedMp4(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("NEWSBOT_TEST_MEDIA_TOOLS")));
        var fixture=dir.resolve("fixture.mp4");
        var encode=new ProcessBuilder("ffmpeg","-v","error","-f","lavfi","-i","color=c=black:s=128x96:r=24",
                "-t","4","-c:v","libx264","-movflags","+faststart",fixture.toString()).start();
        assertTrue(encode.waitFor(15,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0,encode.exitValue());
        var snapshot=MediaSnapshot.captureVideo(fixture);
        java.nio.file.Files.move(fixture,dir.resolve(snapshot.sha256()+".mp4"));
        var loader=new VerifiedVideo(dir.toString());
        assertEquals(snapshot.sha256(),loader.load(snapshot.sha256(),4).sha256());
        assertThrows(IOException.class,()->loader.load(snapshot.sha256(),10));
    }
}

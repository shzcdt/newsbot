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

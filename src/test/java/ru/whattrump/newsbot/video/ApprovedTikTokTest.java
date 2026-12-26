package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.io.IOException;
import ru.whattrump.newsbot.store.MediaSnapshot;
import static org.junit.jupiter.api.Assertions.*;

class ApprovedTikTokTest {
    @Test void acceptsDocumentedTikTokPrimeCdnHostWithoutWideningOtherHosts() {
        assertTrue(ApprovedTikTok.directUrl("https://v16-webapp-prime.us.tiktok.com/video/file.mp4?sig=fixture"));
        assertFalse(ApprovedTikTok.directUrl("https://v16-webapp-prime.us.tiktok.com.attacker.example/file.mp4"));
        assertFalse(ApprovedTikTok.directUrl("http://v16-webapp-prime.us.tiktok.com/file.mp4"));
        assertFalse(ApprovedTikTok.directUrl("https://user@v16-webapp-prime.us.tiktok.com/file.mp4"));
    }

    @Test void verifiedBytesOnly(@TempDir Path dir) throws Exception {
        byte[] bytes={1,2,3};
        String hash=new MediaSnapshot("video",bytes).sha256();
        var clip=new VideoProvider.Clip("12345","https://www.tiktok.com/@demo/video/12345 | test",
                5,null,hash,null,java.time.Instant.now().plusSeconds(120),
                "https://v16-webapp.tiktok.com/download.mp4",true);
        var target=dir.resolve(hash+".mp4");
        assertThrows(IOException.class,()->ApprovedTikTok.cache(clip,dir,(url,p)->Files.write(p,new byte[]{9}),(b,s)->true));
        assertFalse(Files.exists(target));
        assertThrows(IOException.class,()->ApprovedTikTok.cache(clip,dir,(url,p)->Files.write(p,bytes),(b,s)->false));
        assertFalse(Files.exists(target));
        var other=new VideoProvider.Clip("12346",clip.caption(),5,null,hash,null,clip.rightsUntil(),
                clip.downloadUrl(),true);
        assertThrows(IOException.class,()->ApprovedTikTok.cache(other,dir,(url,p)->fail(),(b,s)->true));
        ApprovedTikTok.cache(clip,dir,(url,p)->Files.write(p,bytes),(b,s)->true);
        ApprovedTikTok.cache(clip,dir,(url,p)->fail(),(b,s)->true);
        assertArrayEquals(bytes,Files.readAllBytes(target));
    }

    @Test void refusesPlaybackUrlAndDisabledDownload(@TempDir Path dir) {
        byte[] bytes={1,2,3};
        String hash=new MediaSnapshot("video",bytes).sha256();
        var playback=new VideoProvider.Clip("12345","https://www.tiktok.com/@demo/video/12345",5,null,hash,null,
                java.time.Instant.now().plusSeconds(120),"https://www.tiktok.com/@demo/video/12345",true);
        assertThrows(IOException.class,()->ApprovedTikTok.cache(playback,dir,(url,p)->fail(),(b,s)->true));
        var disabled=new VideoProvider.Clip("12345",playback.caption(),5,null,hash,null,playback.rightsUntil(),
                playback.downloadUrl(),false);
        assertThrows(IOException.class,()->ApprovedTikTok.cache(disabled,dir,(url,p)->fail(),(b,s)->true));
    }
}

package ru.whattrump.newsbot.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class TikTokIndexProviderTest {
    @TempDir Path temp;

    @Test void acceptsOnlyRussianMetadataForExactTikTokIdentityWithDownloadPermission() throws Exception {
        Path fixture=Files.writeString(temp.resolve("fixture.py"),"""
                import json
                print(json.dumps([
                  dict(url="https://www.tiktok.com/@demo/video/123456", speech="Так бывает почти каждую пятницу", seconds=12, downloadEnabled=True),
                  dict(url="https://example.test/@demo/video/234567", speech="Так бывает почти каждую пятницу", seconds=12, downloadEnabled=True),
                  dict(url="https://www.tiktok.com/@demo/video/345678", speech="Так бывает почти каждую пятницу", seconds=12, downloadEnabled=False),
                  dict(url="https://www.tiktok.com/@demo/video/456789", speech="An office scene", seconds=12, downloadEnabled=True)
                ]))
                """);
        var result=new TikTokIndexProvider("python3",fixture.toString()).search("офисный юмор");
        assertEquals(1,result.size());
        assertEquals("123456",result.getFirst().id());
        assertTrue(ApprovedTikTok.sourceMatchesClip(result.getFirst()));
    }

    @Test void missingHelperFallsThroughAndUntrustedUrlNeverDownloads() {
        var index=new TikTokIndexProvider("python3",temp.resolve("absent.py").toString());
        assertTrue(index.search("офисный юмор").isEmpty());
        assertThrows(java.io.IOException.class,()->index.download(new VideoProvider.Clip(
                "123456","https://example.test/@demo/video/123456",12,null,null,null,null,null,true),
                temp.resolve("forbidden.mp4")));
        assertFalse(Files.exists(temp.resolve("forbidden.mp4")));
    }
}

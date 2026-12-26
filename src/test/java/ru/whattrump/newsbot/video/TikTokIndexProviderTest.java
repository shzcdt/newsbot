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

    @Test void inspectedVideoKeepsSearchDescriptionOnlyForMatchingIdentity() throws Exception {
        Path fixture=Files.writeString(temp.resolve("inspect.py"),"""
                import json
                import sys
                assert sys.argv[1:] == ["inspect", "https://www.tiktok.com/@demo/video/123456"]
                print(json.dumps([
                  dict(url=sys.argv[2], speech="Ну вот снова чистить машину", seconds=12, downloadEnabled=True),
                  dict(url="https://www.tiktok.com/@other/video/234567", speech="Так бывает почти каждую пятницу", seconds=12, downloadEnabled=True)
                ]))
                """);
        var clip=new VideoProvider.Clip("123456",
                "https://www.tiktok.com/@demo/video/123456 | caption=Зимний скетч | hashtags=[снег]",
                12,1200L,null,null,null);
        var results=new TikTokIndexProvider("python3",fixture.toString()).inspect(java.util.List.of(clip));
        assertEquals(1,results.size());
        var result=results.getFirst();
        assertTrue(ApprovedTikTok.sourceMatchesClip(result));
        assertTrue(result.caption().contains("Ну вот снова чистить машину"));
        assertTrue(result.caption().contains("Зимний скетч"));
        assertEquals(1200L,result.views());
    }

    @Test void searchesDifferentScenesBeforeAlternativesAndOmitsProseWithoutGenre() {
        var first=idea(90,"два ценника на машине","покупатель в автосалоне юмор","выбор машины скетч");
        var second=idea(80,"таксист услышал цену скетч","неожиданный ценник юмор");
        var third=idea(60,"механик оценивает ремонт реакция");
        var association=new AssociationV41("событие","конфликт","эмоция","необычность","сценарий",
                java.util.List.of(first,second,third));
        assertEquals(java.util.List.of("покупатель в автосалоне юмор","таксист услышал цену скетч",
                "механик оценивает ремонт реакция","выбор машины скетч"),association.tikTokQueries("Новые цены"));
    }

    @Test void lowLiteralParaphraseRiskKeepsConcreteTikTokSceneSearch() {
        var scene=new AssociationV41.Idea("бытовая сцена","Покупатель вертит упаковку и ищет мелкий шрифт",
                "hypothetical","ожидание не совпало",java.util.List.of("покупатель у полки с рыбой русский скетч"),
                java.util.List.of("shopper reads label sketch"),30,70,80,
                java.util.List.of("paraphrase"),"keep");
        var association=new AssociationV41("Сельдь под лососем","ожидание","удивление","этикетка","магазин",
                java.util.List.of(scene));
        assertEquals(java.util.List.of("покупатель у полки с рыбой русский скетч"),
                association.tikTokQueries("Сельдь под лососем"));
    }

    @Test void invalidIdeaDoesNotDiscardOtherTikTokQueries() throws Exception {
        var unsafe=idea(90,"https://example.test/скетч");
        var valid=idea(80,"таксист услышал цену скетч");
        var association=new AssociationV41("событие","конфликт","эмоция","необычность","сценарий",
                java.util.List.of(unsafe,valid,unsafe));
        String json=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(association);
        assertThrows(IllegalArgumentException.class,()->AssociationV41.parse(json));
        assertEquals(java.util.List.of("таксист услышал цену скетч"),
                AssociationV41.parse(json,true).tikTokQueries("Новые цены"));
    }

    private AssociationV41.Idea idea(int search,String... phrases) {
        return new AssociationV41.Idea("реакция","Посетитель видит новый ценник и удивляется",
                "hypothetical","неожиданный расход",java.util.List.of(phrases),java.util.List.of("price reaction"),
                20,70,search,java.util.List.of(),"keep");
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

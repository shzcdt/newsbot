package ru.whattrump.newsbot.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.ops.AlertService;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.store.News;

import java.util.List;

/** Рерайт новости в стиле канала (DeepSeek). Паспорт канала: панель > application.yml */
@Service
public class RewriteService {

    private static final Logger log = LoggerFactory.getLogger(RewriteService.class);
    private static final String SIGNATURE = "👉 О Чём Говорит Трамп? Подписаться";

    public record Result(boolean ok, boolean duplicate, String text) {
        public static Result ok(String t) { return new Result(true, false, t); }
        public static Result dup() { return new Result(false, true, null); }
        public static Result fail() { return new Result(false, false, null); }
    }

    private final DeepSeekClient llm;
    private final RuntimeSettings runtime;
    private final AlertService alerts;

    public RewriteService(DeepSeekClient llm, RuntimeSettings runtime, AlertService alerts) {
        this.llm = llm;
        this.runtime = runtime;
        this.alerts = alerts;
    }

    public Result rewrite(News n, List<String> similarTitles) {
        if (!llm.configured()) {
            alerts.alert("DEEPSEEK_API_KEY не задан (файл .env) — рерайты не работают, цикл пропущен");
            return Result.fail();
        }
        try {
            String out = llm.chat(buildPrompt(n, similarTitles));
            if (out == null) {
                return Result.fail();
            }
            String t = out.strip();
            if (t.equalsIgnoreCase("DUPLICATE")) {
                log.info("LLM сочла дублем: {}", n.getTitle());
                return Result.dup();
            }
            // подпись добавляет система — если модель её написала, убираем
            t = t.replace(SIGNATURE, "").strip();
            if (t.isBlank()) {
                return Result.fail();
            }
            return Result.ok(t);
        } catch (Exception e) {
            log.warn("Ошибка рерайта «{}»: {}", n.getTitle(), e.getMessage());
            return Result.fail();
        }
    }

    String buildPrompt(News n, List<String> similar) {
        String srcText = n.getText() == null ? "" : n.getText();
        if (srcText.length() > 3500) {
            srcText = srcText.substring(0, 3500);
        }
        String sim = (similar == null || similar.isEmpty())
                ? "нет"
                : String.join("\n- ", similar);
        return """
                РОЛЬ:
                Ты — редактор Telegram-канала «О чём говорит Трамп?», переписываешь чужие новостные \
                материалы своими словами. Ты не автор — ты рерайтер.

                ЗАДАЧА:
                Переписать исходный материал так, чтобы:
                - факты, цифры, имена, даты, цитаты — БЕЗ ИЗМЕНЕНИЙ
                - формулировки и порядок слов — другие
                - если источник на английском — пиши сразу по-русски (перевод + рерайт одним шагом)
                - стиль — по паспорту канала

                МОЖНО: порядок слов, синонимы, залог, связки, разбивку предложений.
                
                АТРИБУЦИЯ (кто говорит или выяснил):
                - Никаких анонимных субъектов: не «учёные выяснили», а «учёные Университета Токио выяснили»; не «эксперты предупредили», а «аналитики Bloomberg предупредили».
                - Субъект бери только из источника: университет, институт, компания, ведомство, страна, имя и должность спикера.
                - Если в источнике субъект не назван — пиши нейтрально, но не выдумывай название.
                
                НЕЛЬЗЯ:
                - менять цифры, даты, имена, должности
                - искажать прямые цитаты (только дословно, в кавычках)
                - добавлять факты, которых нет в источнике
                - добавлять ссылки на источник
                - писать о войне и военных действиях (запрещённая тема)
                - собственные комментарии для новостей, только переформулировка того, что уже написано.
                - анонимные формулировки («учёные выяснили», «эксперты считают»), если в источнике назван конкретный субъект

                ФОРМАТ ПОСТА (стиль канала):
                1. Первое предложение — заголовок-факт (без жирного выделения)
                2. 1–3 предложения деталей
                Объём: 300–600 знаков.
                Подпись «%s» НЕ пиши — её добавит система.

                ПАСПОРТ КАНАЛА:
                %s

                ПОХОЖИЕ НАШИ ПОСТЫ ЗА НЕДЕЛЮ (если это та же новость — верни ровно одно слово DUPLICATE):
                - %s

                ИСТОЧНИК:
                Заголовок: %s
                Текст: %s

                ВЫДАЙ ТОЛЬКО ГОТОВЫЙ ТЕКСТ ПОСТА (или DUPLICATE).""".formatted(
                SIGNATURE, runtime.passport() == null ? "" : runtime.passport().strip(),
                sim, n.getTitle() == null ? "" : n.getTitle(), srcText);
    }
}

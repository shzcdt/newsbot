package ru.whattrump.newsbot.pipeline;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.bot.Publisher;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.llm.DeepSeekClient;
import ru.whattrump.newsbot.ops.AlertService;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;

/**
 * Дайджест «Главное за неделю» (воскресенье 18:00): новости за 7 дней, минус уже
 * опубликованные нами, → пре-ранкинг (вес × свежесть, короткий лист для промпта)
 * → один пост от LLM по паспорту канала → черновик редактору (admin/manual)
 * или сразу в канал (auto). Видео к дайджесту не подбирается — это длинный текст.
 */
@Service
public class DigestService {

    private static final Logger log = LoggerFactory.getLogger(DigestService.class);
    private static final DateTimeFormatter DATES = DateTimeFormatter.ofPattern("dd.MM");

    /** Сколько новостей показываем LLM (из них она отберёт top-n сюжетов) */
    private static final int SHORTLIST = 40;
    private static final int MAX_LIST_CHARS = 24_000;

    private final AppProperties props;
    private final NewsRepository newsRepo;
    private final DraftRepository draftRepo;
    private final DeepSeekClient llm;
    private final BotService bot;
    private final Publisher publisher;
    private final AlertService alerts;
    private final RuntimeSettings runtime;

    public DigestService(AppProperties props, NewsRepository newsRepo, DraftRepository draftRepo,
                         DeepSeekClient llm, BotService bot, @Lazy Publisher publisher,
                         AlertService alerts, RuntimeSettings runtime) {
        this.props = props;
        this.newsRepo = newsRepo;
        this.draftRepo = draftRepo;
        this.llm = llm;
        this.bot = bot;
        this.publisher = publisher;
        this.alerts = alerts;
        this.runtime = runtime;
    }

    public void runDigest() {
        try {
            LocalDateTime to = LocalDateTime.now(ZoneOffset.UTC);
            LocalDateTime from = to.minusDays(7);

            // Всё, что накопил часовой ингест, минус то, что уже публиковали/отвергли
            List<News> week = newsRepo
                    .findByStatusInAndPublishedAtAfterOrderByPublishedAtDesc(
                            List.of("new", "sent"), from);

            if (week.isEmpty()) {
                log.info("Дайджест: за неделю нет подходящих новостей — пропускаю");
                bot.notifyEditor("📰 Дайджест не собран: за неделю не накопилось новостей.");
                return;
            }

            List<News> shortlist = week.stream()
                    .sorted(Comparator.comparingDouble(this::score).reversed())
                    .limit(SHORTLIST)
                    .toList();

            String dates = DATES.format(from.atZone(ZoneId.of(props.timezone())).toLocalDate())
                    + "—" + DATES.format(LocalDate.now(ZoneId.of(props.timezone())));
            String post = llm.chat(buildPrompt(dates, shortlist));
            if (post == null || post.isBlank()) {
                alerts.alert("Дайджест: LLM не ответила, пост не собран");
                return;
            }
            post = post.strip();
            if (post.equalsIgnoreCase("DUPLICATE")) {
                log.info("Дайджест: LLM сочла неделю пустой");
                return;
            }

            Draft d = new Draft();
            d.setNewsId(null);          // дайджест — пост про неделю, не про одну новость
            d.setText(post);
            d.setStatus("new");
            d.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
            draftRepo.save(d);

            if ("auto".equalsIgnoreCase(runtime.publishMode())) {
                publisher.publish(d);
            } else {
                bot.sendDraft(d, null);
            }
            log.info("Дайджест собран из {} новостей (shortlist {}), черновик #{}",
                    week.size(), shortlist.size(), d.getId());
        } catch (Exception e) {
            log.error("Дайджест упал", e);
            alerts.alert("Дайджест упал: " + e.getMessage());
        }
    }

    /** Свежесть × вес источника — так же, как в цикле */
    private double score(News n) {
        double weight = props.weightOf(n.getSource());
        long ageMin = n.getPublishedAt() == null ? 999_999
                : Duration.between(n.getPublishedAt(), LocalDateTime.now(ZoneOffset.UTC)).toMinutes();
        return weight * 1.0 / (1 + ageMin / 60.0);
    }

    private String buildPrompt(String dates, List<News> shortlist) {
        StringBuilder list = new StringBuilder();
        for (News n : shortlist) {
            String item = "ИСТОЧНИК: " + n.getSource()
                    + "\nЗАГОЛОВОК: " + n.getTitle()
                    + "\nТЕКСТ: " + truncate(n.getText(), 500)
                    + "\n---\n";
            if (list.length() + item.length() > MAX_LIST_CHARS) {
                break;
            }
            list.append(item);
        }
        return """
                РОЛЬ:
                Ты — редактор Telegram-канала «О чём говорит Трамп?». Собираешь недельный дайджест.

                ФОРМАТ ПОСТА (строго):
                1. Заголовок: 📌 ГЛАВНОЕ ЗА НЕДЕЛЮ [%s]
                2. Одно предложение — общий тон недели
                3. Дальше ~%d сюжетов, каждый в формате:
                   ▫️ Первое предложение — суть новости (заголовок-факт, без жирного)
                   [1 предложение деталей, если нужно]
                4. В конце — вопрос аудитории или лёгкая ирония по итогам недели (одна строка)

                ПРАВИЛА:
                - Факты, цифры, имена — ТОЛЬКО из новостей ниже, ничего не выдумывать
                - Неясный факт — не писать
                - Сюжеты по значимости: важное вверху; объединяй развитие одной темы в один пункт
                - Без канцелярита, «стоит отметить», «в свою очередь»
                - О войне и военных действиях — НИ СЛОВА (запрещённая тема канала)
                - Ирония — только подбором фактов, без авторских комментариев
                - Объём: 1500–2500 знаков

                ПАСПОРТ КАНАЛА:
                %s

                НОВОСТИ ЗА НЕДЕЛЮ:
                %s

                ВЫДАЙ ТОЛЬКО ГОТОВЫЙ ТЕКСТ ПОСТА.""".formatted(
                dates, props.digestTopN(),
                runtime.passport() == null ? "" : runtime.passport().strip(),
                list);
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}

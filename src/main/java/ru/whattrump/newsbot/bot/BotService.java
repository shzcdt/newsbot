package ru.whattrump.newsbot.bot;

import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.CallbackQuery;
import com.pengrad.telegrambot.model.request.InlineKeyboardButton;
import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.model.request.KeyboardButton;
import com.pengrad.telegrambot.model.request.ReplyKeyboardMarkup;
import com.pengrad.telegrambot.request.*;
import com.pengrad.telegrambot.response.BaseResponse;
import com.pengrad.telegrambot.response.SendResponse;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.config.BotProxy;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.pipeline.CycleService;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Telegram-бот: черновики редактору с кнопками «Опубликовать / Отклонить».
 * Без BOT_TOKEN работает в standby — черновики печатаются в консоль.
 */
@Service
public class BotService {

    private static final Logger log = LoggerFactory.getLogger(BotService.class);
    public static final String SIGNATURE = "\n\n👉 О Чём Говорит Трамп? Подписаться";

    private final AppProperties props;
    private final DraftRepository draftRepo;
    private final NewsRepository newsRepo;
    private final Publisher publisher;
    private final CycleService cycle;
    private final RuntimeSettings runtime;
    private final String token;
    private volatile TelegramBot bot;
    private volatile boolean running;

    /** Ручной сбор по кнопке: отдельный поток, чтобы долгий цикл не блокировал кнопки бота */
    private final ExecutorService researchPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "manual-research");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean researchRunning = new AtomicBoolean(false);

    public BotService(AppProperties props,
                      @Value("${bot.token:}") String token,
                      DraftRepository draftRepo,
                      NewsRepository newsRepo,
                      @Lazy Publisher publisher,
                      @Lazy CycleService cycle,
                      RuntimeSettings runtime) {
        this.props = props;
        this.draftRepo = draftRepo;
        this.newsRepo = newsRepo;
        this.publisher = publisher;
        this.cycle = cycle;
        this.runtime = runtime;
        this.token = token;
        if (token == null || token.isBlank()) {
            log.warn("BOT_TOKEN пуст — бот выключен: черновики будут печататься в консоль");
            return;
        }
        tryInit();
    }

    /** Если старт не удался (сеть моргнула) — пробуем каждую минуту, приложение не падает */
    @Scheduled(fixedDelay = 60_000)
    public void ensureRunning() {
        tryInit();
    }

    private synchronized void tryInit() {
        if (running) {
            return;
        }
        if (token == null || token.isBlank()) {
            return;
        }
        try {
            TelegramBot.Builder builder = new TelegramBot.Builder(token);
            if (BotProxy.enabled()) {
                builder.okHttpClient(new OkHttpClient.Builder()
                        .proxy(BotProxy.get())
                        .connectTimeout(25, TimeUnit.SECONDS)
                        .readTimeout(100, TimeUnit.SECONDS) // long polling висит до ~50 c
                        .build());
            }
            TelegramBot b = builder.build();
            b.setUpdatesListener(updates -> {
                for (var u : updates) {
                    if (u.callbackQuery() != null) {
                        handleCallback(u.callbackQuery());
                    } else if (u.message() != null && u.message().text() != null
                            && u.message().chat() != null
                            && u.message().chat().id() == props.editorChatId()) {
                        handleEditorMessage(u.message().text().strip());
                    }
                }
                return UpdatesListener.CONFIRMED_UPDATES_ALL;
            });
            bot = b;
            running = true;
            log.info("Бот запущен (long polling)");
            try {
                sendMenu(MENU_TEXT);
            } catch (Exception e) {
                log.warn("Приветствие не доставлено (сеть): {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("Старт бота не удался — повторю через минуту: {}", e.getMessage());
            bot = null;
        }
    }

    public boolean enabled() {
        return running && bot != null;
    }

    public <T extends BaseRequest<T, R>, R extends BaseResponse> R execute(BaseRequest<T, R> req) {
        return bot.execute(req);
    }

    /** Отправить черновик редактору. Без бота — в консоль (статус не меняем, пост не теряется).
     *  News может быть null (дайджест-пост без конкретной новости). */
    public void sendDraft(Draft d, News n) {
        String sourceBlock = "";
        if (n != null && n.getSource() != null) {
            sourceBlock = "\n\n📎 Источник: " + n.getSource()
                    + (n.getUrl() == null ? "" : "\n" + n.getUrl());
        }
        String text = trimCaption(d.getText() + sourceBlock + SIGNATURE);
        if (!enabled()) {
            log.info("\n========== ЧЕРНОВИК #{} (бот выключен) ==========\n{}\n[видео: {}] [фото: {}]\n==================================================",
                    d.getId(), text, d.getVideoPath() == null ? "нет" : d.getVideoPath(),
                    d.getImageUrl() == null ? "нет" : d.getImageUrl());
            return;
        }
        boolean manual = "manual".equalsIgnoreCase(runtime.publishMode());
        InlineKeyboardMarkup kb = manual ? null : draftKeyboard(d);

        SendResponse resp = null;
        if (d.getVideoPath() != null && new File(d.getVideoPath()).isFile()) {
            SendVideo v = new SendVideo(props.editorChatId(), new File(d.getVideoPath()))
                    .caption(text).supportsStreaming(true);
            if (kb != null) {
                v = v.replyMarkup(kb);
            }
            resp = bot.execute(v);
            if (resp == null || !resp.isOk()) {
                log.warn("Видео черновика #{} не принято Telegram ({}), отправляю без видео",
                        d.getId(), resp == null ? "нет ответа" : resp.description());
            }
        }
        if (resp == null || !resp.isOk()) {
            resp = sendWithOptionalPhoto(props.editorChatId(), d.getImageUrl(), text, kb);
        }

        // Telegram не смог скачать картинку из источника — шлём текстом
        if ((resp == null || !resp.isOk()) && d.getImageUrl() != null) {
            log.warn("Фото черновика #{} не принято Telegram ({}), отправляю без фото",
                    d.getId(), resp == null ? "нет ответа" : resp.description());
            resp = sendWithOptionalPhoto(props.editorChatId(), null, text, kb);
        }

        if (resp != null && resp.isOk()) {
            d.setTgMessageId((long) resp.message().messageId());
            d.setStatus("sent");
            draftRepo.save(d);
            if (n != null) {
                n.setStatus("sent");
                newsRepo.save(n);
            }
        } else {
            log.warn("Черновик #{} не отправлен: {}", d.getId(),
                    resp == null ? "нет ответа Telegram" : resp.description());
        }
    }

    /** Лимит Telegram на подпись к видео/фото — 1024 знака */
    private String trimCaption(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 1024 ? s : s.substring(0, 1021) + "…";
    }

    private InlineKeyboardMarkup draftKeyboard(Draft d) {
        return new InlineKeyboardMarkup(
                new InlineKeyboardButton("✅ Опубликовать").callbackData("pub:" + d.getId()),
                new InlineKeyboardButton("🗑 Отклонить").callbackData("rej:" + d.getId()),
                new InlineKeyboardButton("➕ Ещё").callbackData("more:" + d.getId()));
    }

    private SendResponse sendWithOptionalPhoto(long chatId, String imageUrl, String text, InlineKeyboardMarkup kb) {
        if (imageUrl != null) {
            SendPhoto p = new SendPhoto(chatId, imageUrl).caption(text);
            if (kb != null) {
                p = p.replyMarkup(kb);
            }
            return bot.execute(p);
        }
        SendMessage m = new SendMessage(String.valueOf(chatId), text);
        if (kb != null) {
            m = m.replyMarkup(kb);
        }
        return bot.execute(m);
    }

    private static final String MENU_TEXT =
            "👋 Бот на связи.\n🆕 Новый пост — черновик из уже собранного.\n🔍 Собрать новости — полный сбор по всем источникам.\n"
                    + "Ещё: /status — сводка, /pause и /resume — пауза публикаций.";

    /** Реакция на обычные сообщения редактора: кнопка клавиатуры и команды */
    private void handleEditorMessage(String text) {
        switch (text) {
            case "/start" -> sendMenu(MENU_TEXT);
            case "/newpost", "🆕 Новый пост" -> {
                notifyEditor("🔎 Ищу свежую новость…");
                cycle.sendNextDraft();
            }
            case "/research", "🔍 Собрать новости" -> startResearch();
            case "/pause" -> {
                runtime.setPaused(true);
                notifyEditor("⏸ Пауза: публикации остановлены, новости продолжают собираться. "
                        + "Снять: /resume");
            }
            case "/resume" -> {
                runtime.setPaused(false);
                notifyEditor("▶️ Пауза снята — публикации работают.");
            }
            case "/status" -> notifyEditor(statusText());
            default -> { }
        }
    }

    /** Текст /status: компактная сводка состояния */
    private String statusText() {
        LocalDateTime from = LocalDate.now(ZoneId.of(props.timezone()))
                .atStartOfDay(ZoneId.of(props.timezone())).toInstant()
                .atOffset(ZoneOffset.UTC).toLocalDateTime();
        long published = draftRepo.findByStatus("published").stream()
                .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count();
        long rejected = draftRepo.findByStatus("rejected").stream()
                .filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(from)).count();
        int queue = draftRepo.findByStatus("new").size() + draftRepo.findByStatus("sent").size();
        int fresh = newsRepo.findByStatus("new").size();
        String mode = switch (runtime.publishMode() == null ? "" : runtime.publishMode()) {
            case "auto" -> "авто (публикация без кнопок)";
            case "manual" -> "ручной (пересылаете сами)";
            default -> "админ (по кнопкам)";
        };
        return (runtime.isPaused() ? "⏸ ПАУЗА" : "▶️ Работает")
                + "\nРежим: " + mode
                + "\nСегодня: опубликовано " + published + ", отклонено " + rejected
                + "\nОчередь: " + queue + " черновиков, " + fresh + " свежих новостей"
                + "\nОкно: " + props.window().start() + "–" + props.window().end()
                + " (cron " + props.cycleCron() + ")"
                + "\nМем-видео: " + (runtime.videoEnabled() ? "вкл" : "выкл")
                + (runtime.isPaused() ? "\nСнять паузу: /resume" : "");
    }

    /** Кнопка «🔍 Собрать новости»: полный цикл (сбор по всем источникам → рерайт → черновики)
     *  прямо сейчас, рабочее окно не проверяем. Повторное нажатие во время сбора не запускает второй. */
    private void startResearch() {
        if (!researchRunning.compareAndSet(false, true)) {
            notifyEditor("⏳ Сбор уже идёт — как закончится, пришлю результат.");
            return;
        }
        notifyEditor("🔎 Собираю новости по всем источникам… Это займёт 1–3 минуты.");
        researchPool.submit(() -> {
            int sent = -1;
            try {
                sent = cycle.runCycle(true);
            } catch (Exception e) {
                log.error("Ручной сбор упал", e);
            } finally {
                researchRunning.set(false);
            }
            if (sent < 0) {
                notifyEditor("⚠️ Сбор упал — подробности в алертах и логах.");
            } else if (sent == 0) {
                notifyEditor("🤷 Сбор прошёл, но новых черновиков нет: всё отфильтровалось или это дубликаты.");
            } else {
                notifyEditor("✅ Сбор завершён: отправил черновиков — " + sent
                        + ". Если нужно ещё — «🆕 Новый пост».");
            }
        });
    }

    /** Постоянная клавиатура внизу чата */
    private void sendMenu(String greeting) {
        ReplyKeyboardMarkup kb = new ReplyKeyboardMarkup(new KeyboardButton("🆕 Новый пост"))
                .addRow(new KeyboardButton("🔍 Собрать новости"))
                .resizeKeyboard(true)
                .isPersistent(true);
        execute(new SendMessage(String.valueOf(props.editorChatId()), greeting).replyMarkup(kb));
    }

    private void handleCallback(CallbackQuery cq) {
        try {
            String data = cq.data();
            long chatId = cq.message().chat().id();
            if (chatId != props.editorChatId()) {
                return; // кнопки реагируют только на редактора
            }
            execute(new AnswerCallbackQuery(cq.id()));
            int id = Integer.parseInt(data.substring(data.indexOf(':') + 1));
            Draft d = draftRepo.findById((long) id).orElse(null);
            if (d == null) {
                return;
            }
            if (data.startsWith("pub:")) {
                // Двухшаговое подтверждение: случайный тап в канал не публикует
                InlineKeyboardMarkup confirm = new InlineKeyboardMarkup(
                        new InlineKeyboardButton("❗️ Да, в канал").callbackData("pubok:" + d.getId()),
                        new InlineKeyboardButton("↩️ Отмена").callbackData("cancel:" + d.getId()));
                execute(new EditMessageReplyMarkup(chatId, cq.message().messageId()).replyMarkup(confirm));
            } else if (data.startsWith("pubok:")) {
                publisher.publish(d);
            } else if (data.startsWith("cancel:")) {
                execute(new EditMessageReplyMarkup(chatId, cq.message().messageId()).replyMarkup(draftKeyboard(d)));
            } else if (data.startsWith("rej:")) {
                d.setStatus("rejected");
                draftRepo.save(d);
                newsRepo.findById(d.getNewsId()).ifPresent(n -> {
                    n.setStatus("rejected");
                    newsRepo.save(n);
                });
                execute(new EditMessageReplyMarkup(chatId, cq.message().messageId()).replyMarkup(new InlineKeyboardMarkup()));
                execute(new SendMessage(String.valueOf(chatId), "🗑 Отклонено — подбираю другую новость…"));
                cycle.sendNextDraft();
                log.info("Черновик #{} отклонён", id);
            } else if (data.startsWith("more:")) {
                execute(new SendMessage(String.valueOf(chatId), "🔎 Ищу ещё одну новость…"));
                cycle.sendNextDraft();
            }
        } catch (Exception e) {
            log.warn("Ошибка колбэка: {}", e.getMessage());
        }
    }

    /** Сообщение редактору в личку (если бот включён) */
    public void notifyEditor(String text) {
        if (!enabled()) {
            log.info("Бот выключен, сообщение редактору: {}", text);
            return;
        }
        execute(new SendMessage(String.valueOf(props.editorChatId()), text));
    }
}

package ru.whattrump.newsbot.bot;

import com.pengrad.telegrambot.TelegramBot;
import com.pengrad.telegrambot.UpdatesListener;
import com.pengrad.telegrambot.model.CallbackQuery;
import com.pengrad.telegrambot.model.request.InlineKeyboardButton;
import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.model.request.KeyboardButton;
import com.pengrad.telegrambot.model.request.ReplyKeyboardMarkup;
import com.pengrad.telegrambot.request.AnswerCallbackQuery;
import com.pengrad.telegrambot.request.BaseRequest;
import com.pengrad.telegrambot.request.EditMessageReplyMarkup;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SendPhoto;
import com.pengrad.telegrambot.response.BaseResponse;
import com.pengrad.telegrambot.response.SendResponse;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.pipeline.CycleService;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;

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
    private TelegramBot bot;

    public BotService(AppProperties props,
                      @Value("${bot.token:}") String token,
                      DraftRepository draftRepo,
                      NewsRepository newsRepo,
                      @Lazy Publisher publisher,
                      @Lazy CycleService cycle) {
        this.props = props;
        this.draftRepo = draftRepo;
        this.newsRepo = newsRepo;
        this.publisher = publisher;
        this.cycle = cycle;
        if (token == null || token.isBlank()) {
            log.warn("BOT_TOKEN пуст — бот выключен: черновики будут печататься в консоль");
            return;
        }
        this.bot = new TelegramBot(token);
        bot.setUpdatesListener(updates -> {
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
        log.info("Бот запущен (long polling)");
        sendMenu("👋 Бот на связи. Жмите «🆕 Новый пост» — пришлю свежий черновик в любое время.");
    }

    public boolean enabled() {
        return bot != null;
    }

    public <T extends BaseRequest<T, R>, R extends BaseResponse> R execute(BaseRequest<T, R> req) {
        return bot.execute(req);
    }

    /** Отправить черновик редактору. Без бота — в консоль (статус не меняем, пост не теряется) */
    public void sendDraft(Draft d, News n) {
        String sourceBlock = "";
        if (n != null && n.getSource() != null) {
            sourceBlock = "\n\n📎 Источник: " + n.getSource()
                    + (n.getUrl() == null ? "" : "\n" + n.getUrl());
        }
        String text = d.getText() + sourceBlock + SIGNATURE;
        if (!enabled()) {
            log.info("\n========== ЧЕРНОВИК #{} (бот выключен) ==========\n{}\n[фото: {}]\n==================================================",
                    d.getId(), text, d.getImageUrl() == null ? "нет" : d.getImageUrl());
            return;
        }
        boolean manual = "manual".equalsIgnoreCase(props.publishMode());
        InlineKeyboardMarkup kb = manual ? null : new InlineKeyboardMarkup(
                new InlineKeyboardButton("✅ Опубликовать").callbackData("pub:" + d.getId()),
                new InlineKeyboardButton("🗑 Отклонить").callbackData("rej:" + d.getId()),
                new InlineKeyboardButton("➕ Ещё").callbackData("more:" + d.getId()));

        SendResponse resp = sendWithOptionalPhoto(props.editorChatId(), d.getImageUrl(), text, kb);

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
            n.setStatus("sent");
            newsRepo.save(n);
        } else {
            log.warn("Черновик #{} не отправлен: {}", d.getId(),
                    resp == null ? "нет ответа Telegram" : resp.description());
        }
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

    /** Реакция на обычные сообщения редактора: кнопка клавиатуры и команды */
    private void handleEditorMessage(String text) {
        switch (text) {
            case "/start" -> sendMenu("👋 Бот на связи. Жмите «🆕 Новый пост» — пришлю свежий черновик в любое время.");
            case "/newpost", "🆕 Новый пост" -> {
                notifyEditor("🔎 Ищу свежую новость…");
                cycle.sendNextDraft();
            }
            default -> { }
        }
    }

    /** Постоянная клавиатура внизу чата */
    private void sendMenu(String greeting) {
        ReplyKeyboardMarkup kb = new ReplyKeyboardMarkup(new KeyboardButton("🆕 Новый пост"))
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
                publisher.publish(d);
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

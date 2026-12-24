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
import ru.whattrump.newsbot.store.PublicationLedger;
import ru.whattrump.newsbot.store.MediaSnapshot;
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

    private final AppProperties props;
    private final DraftRepository draftRepo;
    private final NewsRepository newsRepo;
    private final Publisher publisher;
    private final PublicationLedger ledger;
    private final ru.whattrump.newsbot.video.VerifiedVideo verifiedVideo;
    private final ru.whattrump.newsbot.video.VideoSuggestions suggestions;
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
                      RuntimeSettings runtime, PublicationLedger ledger, ru.whattrump.newsbot.video.VideoSuggestions suggestions, ru.whattrump.newsbot.video.VerifiedVideo verifiedVideo) {
        this.ledger = ledger;
        this.suggestions = suggestions;
        this.verifiedVideo = verifiedVideo;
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
    }

    /** Если старт не удался (сеть моргнула) — пробуем каждую минуту, приложение не падает */
    @Scheduled(fixedDelay = 60_000)
    public void ensureRunning() {
        tryInit();
    }

    @Value("${app.v2.tiktok-index-enabled:false}")
    private boolean tikTokIndex;

    @jakarta.annotation.PostConstruct
    private synchronized void tryInit() {
        if (runtime.pilot() && !runtime.validPilot()) {
            log.warn("Пилот заблокирован: проверьте отдельный чат, shadow и запрет публикации");
            return;
        }
        if (running) {
            return;
        }
        if (token == null || token.isBlank()) {
            return;
        }
        try {
            TelegramBot.Builder builder = new TelegramBot.Builder(token);
            var http = new OkHttpClient.Builder()
                    .retryOnConnectionFailure(false)
                    .followRedirects(false)
                    .addNetworkInterceptor(chain -> {
                        var response = chain.proceed(chain.request());
                        // OkHttp повторяет 503 с Retry-After: 0 независимо от retryOnConnectionFailure.
                        if (response.code() == 503) {
                            return response.newBuilder().removeHeader("Retry-After").build();
                        }
                        return response;
                    })
                    .connectTimeout(25, TimeUnit.SECONDS)
                    .readTimeout(100, TimeUnit.SECONDS);
            if (BotProxy.enabled()) http.proxy(BotProxy.get());
            builder.okHttpClient(http.build());
            TelegramBot b = builder.build();
            if (!(runtime.pilot() && tikTokIndex)) b.setUpdatesListener(updates -> {
                for (var u : updates) {
                    if (u.callbackQuery() != null) {
                        handleCallback(u.callbackQuery());
                    } else if (u.message() != null && u.message().text() != null
                            && u.message().chat() != null
                            && u.message().from() != null
                            && u.message().from().id() == props.editorChatId()
                            && u.message().chat().id() == props.editorChatId()) {
                        handleEditorMessage(u.message().text().strip());
                    }
                }
                return UpdatesListener.CONFIRMED_UPDATES_ALL;
            });
            bot = b;
            running = true;
            log.info(runtime.pilot() && tikTokIndex ? "Тестовый бот готов к отправке" : "Бот запущен (long polling)");
            try {
                if (!runtime.pilot()) sendMenu(MENU_TEXT);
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
        MediaSnapshot initial=null;
        if (n!=null && d.getId()!=null && "new".equals(d.getStatus()) && enabled() &&
                "admin".equals(runtime.publishMode()) && previewCaption(d,n).length()<=1024 &&
                suggestions!=null && verifiedVideo!=null) {
            for (var asset:suggestions.assets(d.getId())) {
                try {
                    var snapshot=verifiedVideo.load(asset.hash(),asset.seconds());
                    if (ledger.attachInitial(d,asset.id(),asset.position(),snapshot.sha256(),asset.version())) {
                        initial=snapshot;
                        break;
                    }
                } catch (java.io.IOException | IllegalArgumentException error) {
                    log.warn("Вариант {} пропущен для первого предпросмотра #{}",asset.position(),d.getId());
                }
            }
        }
        if (runtime.pilot() && tikTokIndex && initial==null) return;
        sendDraft(d,n,initial);
    }

    private String previewCaption(Draft d,News n) {
        String sourceBlock = n==null || n.getSource()==null ? "" : "\n\n📎 Источник: " + n.getSource()
                + (n.getUrl()==null ? "" : "\n" + n.getUrl());
        return d.getText()+sourceBlock+runtime.signature();
    }

    /** Проверенная копия передаётся по значению. */
    void sendDraft(Draft d, News n, MediaSnapshot preparedMedia) {
        String text = previewCaption(d,n);
        if (text.length() > 4096) {
            notifyEditor("Черновик #" + d.getId() + " превышает лимит Telegram. Нужна ручная редактура.");
            return;
        }
        if (text.length() > 1024) {
            d.setImageUrl(null);
            d.setVideoPath(null);
        }
        if (!enabled()) {
            log.info("\n========== ЧЕРНОВИК #{} (бот выключен) ==========\n{}\n[видео: {}] [фото: {}]\n==================================================",
                    d.getId(), text, d.getVideoPath() == null ? "нет" : d.getVideoPath(),
                    d.getImageUrl() == null ? "нет" : d.getImageUrl());
            return;
        }
        boolean manual = "manual".equalsIgnoreCase(runtime.publishMode());
        String token = ledger.token();
        InlineKeyboardMarkup kb = manual ? null : draftKeyboard(token);

        MediaSnapshot snapshot = text.length() <= 1024 ? preparedMedia : null;
        d.setVideoPath(null);
        // URL не закрепляет байты. Используем текст до импорта проверенной копии изображения.
        d.setImageUrl(null);
        SendResponse resp;
        if (snapshot == null) {
            d.setVideoPath(null);
            resp = sendWithOptionalPhoto(props.editorChatId(), null, text, kb);
        } else if ("photo".equals(snapshot.kind())) {
            d.setVideoPath(null);
            var upload = new SendPhoto(props.editorChatId(), snapshot.payload()).caption(text);
            if (kb != null) upload.replyMarkup(kb);
            resp = execute(upload);
        } else {
            var upload = new SendVideo(props.editorChatId(), snapshot.payload()).caption(text)
                    .supportsStreaming(true);
            if (kb != null) upload.replyMarkup(kb);
            resp = execute(upload);
            if (resp!=null && resp.isOk() && resp.message()!=null && resp.message().video()!=null) {
                log.info("Telegram подтвердил SendVideo: черновик #{}, message_id={}, sha256={}",
                        d.getId(),resp.message().messageId(),snapshot.sha256());
            }
        }

        if (resp != null && resp.isOk()) {
            d.setTgMessageId((long) resp.message().messageId());
            d.setStatus("sent");
            draftRepo.save(d);
            if (!manual) ledger.bind(d, token, snapshot);
            if (n != null) {
                n.setStatus("sent");
                newsRepo.save(n);
            }
        } else {
            log.warn("Черновик #{} не отправлен: {}", d.getId(),
                    resp == null ? "нет ответа Telegram" : resp.description());
        }
    }

    private InlineKeyboardMarkup draftKeyboard(String token) {
        return new InlineKeyboardMarkup(
                new InlineKeyboardButton("Опубликовать").callbackData("pub:" + token),
                new InlineKeyboardButton("Отклонить новость").callbackData("rej:" + token))
                .addRow(new InlineKeyboardButton("Следующий мем").callbackData("nextm:" + token),
                        new InlineKeyboardButton("Заменить мем").callbackData("replm:" + token))
                .addRow(new InlineKeyboardButton("Отклонить мем").callbackData("rejm:" + token),
                        new InlineKeyboardButton("Без мема").callbackData("nom:" + token),
                        new InlineKeyboardButton("Переписать текст").callbackData("rewrite:" + token));
    }

    private void revise(Draft draft,String token,String action) throws java.io.IOException {
        if (draft.getNewsId()==null || !"admin".equals(runtime.publishMode())) return;
        var news=newsRepo.findById(draft.getNewsId()).orElse(null);
        if (news==null) return;
        var old=suggestions.currentAsset(draft.getId());
        ru.whattrump.newsbot.video.VideoSuggestions.Asset asset=null;
        MediaSnapshot snapshot=null;
        if ("nextm".equals(action) || "replm".equals(action)) {
            asset=suggestions.nextAsset(draft.getId()).orElse(null);
            if (asset==null) {
                notifyEditor("Следующий разрешённый мем недоступен.");
                return;
            }
            String caption=draft.getText()+runtime.signature()+"\n\n📎 Источник: "+
                    java.util.Objects.toString(news.getSource(),"")+"\n"+java.util.Objects.toString(news.getUrl(),"");
            if (caption.length()>1024) {
                notifyEditor("С текущим текстом карточка не помещается в видеоподпись.");
                return;
            }
            snapshot=verifiedVideo.load(asset.hash(),asset.seconds());
        }
        if ("rewrite".equals(action)) {
            snapshot=ledger.media(draft);
            if (snapshot!=null && "video".equals(snapshot.kind())) {
                asset=suggestions.currentAsset(draft.getId()).orElse(null);
                if (asset==null || !asset.hash().equals(snapshot.sha256())) {
                    notifyEditor("Права на ранее выбранное видео недействительны. Сначала выберите другое видео или «Без мема».");
                    return;
                }
            }
        }
        if (!ledger.beginRevision(draft,token,asset==null?null:asset.id(),
                asset==null?null:asset.position(),asset==null?null:asset.hash(),asset==null?null:asset.version())) return;
        if ("rejm".equals(action) && old.isPresent()) suggestions.feedback(draft.getId(),old.get().position(),false,null,old.get().version());
        if ("rewrite".equals(action)) {
            ledger.recordTextRevision(draft,token);
            var result=cycle.rewriteForModeration(news);
            int length=result.map(String::length).orElse(0)+runtime.signature().length()+
                    java.util.Objects.toString(news.getUrl(),"").length()+java.util.Objects.toString(news.getSource(),"").length()+20;
            if (result.isPresent() && length<=(snapshot==null?4096:1024)) draft.setText(result.get());
            else notifyEditor("Новый текст не прошёл проверку или не помещается. Сохранены прежний текст и медиа.");
        }
        draft.setVideoPath(null);
        draft.setImageUrl(null);
        sendDraft(draft,news,snapshot);
    }

    private SendResponse sendWithOptionalPhoto(long chatId, String imageUrl, String text, InlineKeyboardMarkup kb) {
        if (imageUrl != null) {
            SendPhoto p = new SendPhoto(chatId, imageUrl).caption(text);
            if (kb != null) {
                p = p.replyMarkup(kb);
            }
            return execute(p);
        }
        SendMessage m = new SendMessage(String.valueOf(chatId), text);
        if (kb != null) {
            m = m.replyMarkup(kb);
        }
        return execute(m);
    }

    private static final String MENU_TEXT =
            "👋 Бот на связи.\n🆕 Новый пост — черновик из уже собранного.\n🔍 Собрать новости — полный сбор по всем источникам.\n"
                    + "Ещё: /status — сводка, /pause и /resume — пауза публикаций. /unknown — сверка доставки.";

    /** Реакция на обычные сообщения редактора: кнопка клавиатуры и команды */
    private void handleMemeCommand(String text) {
        String[] parts = text.split("\\s+",5);
        try {
            long draft = Long.parseLong(parts[1]);
            if ("/memes".equals(parts[0]) && parts.length==2) {
                var picks = suggestions.find(draft);
                if (picks.isEmpty()) {
                    notifyEditor("Для этой карточки нет доступных видео.");
                    return;
                }
                var listing = new StringBuilder("Варианты по текстовым метаданным для #").append(draft);
                for (var pick : picks) {
                    listing.append("\n").append(pick.position()).append(". ")
                            .append(pick.caption(),0,Math.min(400,pick.caption().length()));
                    if (!pick.attachable()) listing.append(" — только метаданные").append("\n");
                    if (pick.url()!=null) listing.append("\n").append(pick.url());
                }
                listing.append("\n/meme ").append(draft).append(" 1 approve или reject. Можно дописать причину.");
                notifyEditor(listing.toString());
                return;
            }
            if ("/meme".equals(parts[0]) && parts.length>=4 && java.util.Set.of("approve","reject").contains(parts[3])) {
                boolean saved = suggestions.feedback(draft,Integer.parseInt(parts[2]),"approve".equals(parts[3]),
                        parts.length==5?parts[4]:null);
                notifyEditor(saved?"Оценка мема записана.": "Оценка уже записана или вариант недоступен.");
                return;
            }
        } catch (IllegalArgumentException ex) {
            notifyEditor("Проверьте номер карточки, номер варианта и длину причины.");
            return;
        }
        notifyEditor("Команды /memes <черновик> и /meme <черновик> <вариант> approve|reject [причина].");
    }

    private void handleEditorMessage(String text) {
        if (text.matches("/reissue [0-9]{1,18} checked")) {
            long id=Long.parseLong(text.split(" ")[1]);
            var draft=draftRepo.findById(id).orElse(null);
            var news=draft==null || draft.getNewsId()==null ? null : newsRepo.findById(draft.getNewsId()).orElse(null);
            if (!"admin".equals(runtime.publishMode()) || news==null || draft.getText()==null ||
                    draft.getText().isBlank() || previewCaption(draft,news).length()>4096 || !ledger.claimLegacy(draft)) {
                notifyEditor("Перевыпуск недоступен. Проверьте статус, дубликаты и журнал публикаций.");
                return;
            }
            sendDraft(draft,news,null);
            return;
        }
        if (text.matches("/recover [0-9]{1,18} checked")) {
            long draft=Long.parseLong(text.split(" ")[1]);
            notifyEditor(ledger.closeStalledRevision(draft) ? "Карточка закрыта. Отправки не повторялись."
                    : "Карточка не зависла или по ней есть запись публикации.");
            return;
        }
        if (text.startsWith("/memes ") || text.startsWith("/meme ")) {
            handleMemeCommand(text);
            return;
        }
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
            case "/unknown" -> {
                var slots = ledger.unresolved();
                notifyEditor(slots.isEmpty() ? "Нет публикаций для сверки."
                        : "Проверьте канал вручную. Последние слоты: " + String.join(", ", slots));
            }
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

    void handleCallback(CallbackQuery cq) {
        try {
            if (cq.message() == null || cq.from() == null || cq.data() == null) return;
            long chatId = cq.message().chat().id();
            long editor = cq.from().id();
            if (chatId != props.editorChatId() || editor != props.editorChatId()) return;
            int message = cq.message().messageId();
            String[] parts = cq.data().split(":", 2);
            if (parts.length != 2) return;
            String action = parts[0];
            String token = parts[1];
            Long id = ledger.lookup(token, editor, chatId, message);
            if (id == null) {
                execute(new AnswerCallbackQuery(cq.id()).text("Карточка устарела"));
                return;
            }
            execute(new AnswerCallbackQuery(cq.id()));
            Draft d = draftRepo.findById(id).orElse(null);
            if (d == null) return;
            if ("pubok".equals(action)) {
                publisher.publish(d, token);
                return;
            }
            if (java.util.Set.of("nextm","replm","rejm","nom","rewrite").contains(action)) {
                revise(d,token,action);
                return;
            }
            String next = ledger.token();
            if (!ledger.advance(d, token, action, next)) return;
            InlineKeyboardMarkup keyboard = switch (action) {
                case "pub" -> new InlineKeyboardMarkup(
                        new InlineKeyboardButton("❗️ Да, в канал").callbackData("pubok:" + next),
                        new InlineKeyboardButton("↩️ Отмена").callbackData("cancel:" + next));
                case "rej" -> new InlineKeyboardMarkup();
                default -> draftKeyboard(next);
            };
            execute(new EditMessageReplyMarkup(chatId, message).replyMarkup(keyboard));
            if ("rej".equals(action) || "more".equals(action)) cycle.sendNextDraft();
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

package ru.whattrump.newsbot.bot;

import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.request.DeleteMessage;
import com.pengrad.telegrambot.request.EditMessageReplyMarkup;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SendPhoto;
import com.pengrad.telegrambot.request.SendVideo;
import com.pengrad.telegrambot.response.SendResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.store.PublicationLedger;
import org.springframework.transaction.support.TransactionTemplate;
import ru.whattrump.newsbot.ops.RuntimeSettings;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;

import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;
import ru.whattrump.newsbot.store.OwnPost;
import ru.whattrump.newsbot.store.OwnPostRepository;
import ru.whattrump.newsbot.util.HashUtil;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Публикация утверждённого черновика в канал (бот-админ): один подтверждённый вариант */
@Service
public class Publisher {

    private static final Logger log = LoggerFactory.getLogger(Publisher.class);
    private static final int CAPTION_MAX = 1024;   // лимит Telegram для видео/фото

    private final AppProperties props;
    private final BotService bot;
    private final DraftRepository draftRepo;
    private final NewsRepository newsRepo;
    private final OwnPostRepository ownRepo;
    private final PublicationLedger ledger;
    private final TransactionTemplate tx;
    private final RuntimeSettings runtime;
    private final boolean publishEnabled;

    public Publisher(AppProperties props, BotService bot, DraftRepository draftRepo,
                     NewsRepository newsRepo, OwnPostRepository ownRepo, PublicationLedger ledger, TransactionTemplate tx,
                     RuntimeSettings runtime,
                     @Value("${app.publish-enabled:false}") boolean publishEnabled) {
        this.props = props;
        this.bot = bot;
        this.draftRepo = draftRepo;
        this.newsRepo = newsRepo;
        this.ownRepo = ownRepo;
        this.ledger = ledger;
        this.tx = tx;
        this.runtime = runtime;
        this.publishEnabled = publishEnabled;
    }

    void publish(Draft d, String confirmation) {
        // 🔒 Предохранитель: пока app.publish-enabled=false, в канал не уходит НИЧЕГО
        if (!publishEnabled) {
            log.warn("ПУБЛИКАЦИЯ ЗАБЛОКИРОВАНА (publish-enabled=false), черновик #{} не отправлен", d.getId());
            bot.notifyEditor("🚫 Публикация в канал сейчас заблокирована настройками (publish-enabled=false). "
                    + "Черновик остался без изменений.");
            return;
        }
        // ⏸ Пауза из панели/команды: сбор стоит, публикация тоже; черновик ждёт
        if (runtime.isPaused()) {
            log.warn("ПАУЗА публикаций — черновик #{} не отправлен (остался в очереди)", d.getId());
            bot.notifyEditor("⏸ Публикация на паузе — черновик #" + d.getId()
                    + " ждёт. Снять: /resume или в панели.");
            return;
        }
        if (!bot.enabled()) {
            log.warn("Бот выключен — публикация невозможна (черновик #{})", d.getId());
            return;
        }
        News n = newsRepo.findById(d.getNewsId() == null ? -1 : d.getNewsId()).orElse(null);
        String text = d.getText() + runtime.signature();
        var media = ledger.media(d);
        int limit = media != null ? CAPTION_MAX : 4096;
        if (text.length()>limit) {
            bot.notifyEditor("Текст не помещается в подтверждённый формат");
            return;
        }

        if ("manual".equalsIgnoreCase(runtime.publishMode())) {
            log.info("Ручной режим: черновик #{} уже в личке без кнопок — опубликуйте пересылкой", d.getId());
            return;
        }

        if (media == null && (d.getImageUrl() != null || d.getVideoPath() != null)) {
            bot.notifyEditor("Медиа не закреплено за карточкой. Запросите обновлённую карточку.");
            return;
        }
        if (!ledger.advance(d, confirmation, "pubok", ledger.token(), media)) return;
        long msgId;
        try {
            SendResponse resp = sendToChannel(media, text);
            if (resp == null || !resp.isOk() || resp.message() == null) {
                throw new IllegalStateException("Нет подтверждения доставки");
            }
            msgId = resp.message().messageId();
            tx.executeWithoutResult(status -> persist(d, n, msgId));
        } catch (RuntimeException error) {
            log.error("Неопределённый результат публикации #{}", d.getId());
            ledger.finish(d, null);
            bot.notifyEditor("⚠️ Проверьте канал вручную для #" + d.getId() + ". Повтор заблокирован.");
            return;
        }
        if (d.getTgMessageId() != null) {
            bot.execute(new EditMessageReplyMarkup(props.editorChatId(),
                    d.getTgMessageId().intValue()).replyMarkup(new InlineKeyboardMarkup()));
        }
        bot.notifyEditor("✅ Опубликовано: https://t.me/" + props.channelUsername() + "/" + msgId);
        log.info("Опубликовано: https://t.me/{}/{}", props.channelUsername(), msgId);
    }

    private void persist(Draft d, News n, long msgId) {
        ledger.finish(d, msgId);
        d.setChannelMessageId(msgId);
        d.setStatus("published");
        draftRepo.save(d);
        if (n != null) {
            n.setStatus("published");
            newsRepo.save(n);
        }

        OwnPost op = new OwnPost();
        op.setMessageId(msgId);
        String t = d.getText();
        int nl = t.indexOf('\n');
        op.setTitle(nl > 0 ? t.substring(0, nl) : t);
        op.setText(t);
        op.setUrl("https://t.me/" + props.channelUsername() + "/" + msgId);
        op.setPublishedAt(LocalDateTime.now(ZoneOffset.UTC));
        op.setHash(HashUtil.sha256(t));
        op.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        ownRepo.save(op);
    }

    /** Удалить наш пост из канала (кнопка в панели: пост всплыл плохим) */
    public boolean deleteChannelPost(Draft d) {
        if (!publishEnabled || d == null || d.getChannelMessageId() == null || !bot.enabled()) {
            return false;
        }
        var resp = bot.execute(new DeleteMessage("@" + props.channelUsername(),
                d.getChannelMessageId().intValue()));
        boolean ok = resp != null && resp.isOk();
        if (ok) {
            log.info("Пост {} удалён из канала (черновик #{})", d.getChannelMessageId(), d.getId());
        }
        return ok;
    }

    private SendResponse sendToChannel(ru.whattrump.newsbot.store.MediaSnapshot snapshot, String text) {
        String channel = "@" + props.channelUsername();
        if (snapshot == null) return bot.execute(new SendMessage(channel, text));
        if ("video".equals(snapshot.kind()))
            return bot.execute(new SendVideo(channel, snapshot.payload()).caption(text).supportsStreaming(true));
        return bot.execute(new SendPhoto(channel, snapshot.payload()).caption(text));
    }
}

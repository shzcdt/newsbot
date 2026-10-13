package ru.whattrump.newsbot.bot;

import com.pengrad.telegrambot.model.request.InlineKeyboardMarkup;
import com.pengrad.telegrambot.request.EditMessageReplyMarkup;
import com.pengrad.telegrambot.request.SendMessage;
import com.pengrad.telegrambot.request.SendPhoto;
import com.pengrad.telegrambot.response.SendResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.llm.EmbeddingClient;
import ru.whattrump.newsbot.store.Draft;
import ru.whattrump.newsbot.store.DraftRepository;
import ru.whattrump.newsbot.store.EmbedUtil;
import ru.whattrump.newsbot.store.News;
import ru.whattrump.newsbot.store.NewsRepository;
import ru.whattrump.newsbot.store.OwnPost;
import ru.whattrump.newsbot.store.OwnPostRepository;
import ru.whattrump.newsbot.util.HashUtil;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Публикация утверждённого черновика в канал (бот-админ) */
@Service
public class Publisher {

    private static final Logger log = LoggerFactory.getLogger(Publisher.class);

    private final AppProperties props;
    private final BotService bot;
    private final DraftRepository draftRepo;
    private final NewsRepository newsRepo;
    private final OwnPostRepository ownRepo;
    private final EmbeddingClient embeddings;
    private final boolean publishEnabled;

    public Publisher(AppProperties props, BotService bot, DraftRepository draftRepo,
                     NewsRepository newsRepo, OwnPostRepository ownRepo, EmbeddingClient embeddings,
                     @Value("${app.publish-enabled:false}") boolean publishEnabled) {
        this.props = props;
        this.bot = bot;
        this.draftRepo = draftRepo;
        this.newsRepo = newsRepo;
        this.ownRepo = ownRepo;
        this.embeddings = embeddings;
        this.publishEnabled = publishEnabled;
    }

    public void publish(Draft d) {
        // 🔒 Предохранитель: пока app.publish-enabled=false, в канал не уходит НИЧЕГО
        if (!publishEnabled) {
            log.warn("ПУБЛИКАЦИЯ ЗАБЛОКИРОВАНА (publish-enabled=false), черновик #{} не отправлен", d.getId());
            bot.execute(new SendMessage(String.valueOf(props.editorChatId()),
                    "🚫 Публикация в канал сейчас заблокирована настройками (publish-enabled=false). "
                            + "Черновик остался в личке без изменений."));
            return;
        }
        if (!bot.enabled()) {
            log.warn("Бот выключен — публикация невозможна (черновик #{})", d.getId());
            return;
        }
        News n = newsRepo.findById(d.getNewsId()).orElse(null);
        String text = d.getText() + BotService.SIGNATURE;

        if ("manual".equalsIgnoreCase(props.publishMode())) {
            log.info("Ручной режим: черновик #{} уже в личке без кнопок — опубликуйте пересылкой", d.getId());
            return;
        }

        SendResponse resp = d.getImageUrl() != null
                ? bot.execute(new SendPhoto("@" + props.channelUsername(), d.getImageUrl()).caption(text))
                : bot.execute(new SendMessage("@" + props.channelUsername(), text));

        // Telegram не смог скачать картинку — публикуем текстом, пост не теряем
        if ((resp == null || !resp.isOk()) && d.getImageUrl() != null) {
            log.warn("Фото не опубликовалось в канал ({}), публикую текстом",
                    resp == null ? "нет ответа" : resp.description());
            resp = bot.execute(new SendMessage("@" + props.channelUsername(), text));
        }

        if (resp == null || !resp.isOk()) {
            log.warn("Публикация не удалась: {}", resp == null ? "нет ответа" : resp.description());
            bot.execute(new SendMessage(String.valueOf(props.editorChatId()),
                    "⚠️ Не смог опубликовать черновик #" + d.getId() + " — попробуйте ещё раз"));
            return;
        }

        long msgId = resp.message().messageId();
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
        if (embeddings.enabled()) {
            float[] v = embeddings.embed(t);
            if (v != null) {
                op.setEmbedding(EmbedUtil.toBytes(v));
            }
        }
        ownRepo.save(op);

        if (d.getTgMessageId() != null) {
            bot.execute(new EditMessageReplyMarkup(props.editorChatId(),
                    d.getTgMessageId().intValue()).replyMarkup(new InlineKeyboardMarkup()));
        }
        bot.execute(new SendMessage(String.valueOf(props.editorChatId()),
                "✅ Опубликовано: https://t.me/" + props.channelUsername() + "/" + msgId));
        log.info("Опубликовано: https://t.me/{}/{}", props.channelUsername(), msgId);
    }
}

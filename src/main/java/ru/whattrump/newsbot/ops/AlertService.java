package ru.whattrump.newsbot.ops;

import com.pengrad.telegrambot.request.SendMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.bot.BotService;
import ru.whattrump.newsbot.config.AppProperties;

import java.util.concurrent.atomic.AtomicLong;

/** Алерты редактору с анти-спамом: не чаще, чем раз в N минут */
@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final AppProperties props;
    private final BotService bot;
    private final AtomicLong lastAlertAt = new AtomicLong(0);

    public AlertService(AppProperties props, BotService bot) {
        this.props = props;
        this.bot = bot;
    }

    public void alert(String text) {
        long now = System.currentTimeMillis();
        long minIntervalMs = props.alertMinIntervalMinutes() * 60_000L;
        long last = lastAlertAt.get();
        if (now - last < minIntervalMs) {
            log.warn("АЛЕРТ (подавлен анти-спамом): {}", text);
            return;
        }
        lastAlertAt.set(now);
        log.warn("АЛЕРТ: {}", text);
        if (bot.enabled()) {
            try {
                bot.execute(new SendMessage(String.valueOf(props.editorChatId()), "⚠️ " + text));
            } catch (Exception e) {
                log.warn("Алерт не доставлен: {}", e.getMessage());
            }
        }
    }
}

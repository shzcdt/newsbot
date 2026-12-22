package ru.whattrump.newsbot.config;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;

/**
 * Прокси для трафика к Telegram: BOT_PROXY=socks5://host:port (или http://host:port).
 * Не задан/пуст — работаем напрямую. createUnresolved: имя хоста резолвит прокси,
 * а не локальный (возможно подменённый) DNS.
 */
public final class BotProxy {

    private static final Proxy PROXY = parse(System.getenv("BOT_PROXY"));

    private BotProxy() {
    }

    public static Proxy get() {
        return PROXY;
    }

    public static boolean enabled() {
        return PROXY != Proxy.NO_PROXY;
    }

    private static Proxy parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Proxy.NO_PROXY;
        }
        try {
            URI u = URI.create(raw.strip());
            Proxy.Type type = "http".equalsIgnoreCase(u.getScheme()) ? Proxy.Type.HTTP : Proxy.Type.SOCKS;
            return new Proxy(type, InetSocketAddress.createUnresolved(u.getHost(), u.getPort()));
        } catch (Exception e) {
            return Proxy.NO_PROXY;
        }
    }
}

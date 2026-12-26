package ru.whattrump.newsbot.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.whattrump.newsbot.config.AppProperties;
import ru.whattrump.newsbot.store.Setting;
import ru.whattrump.newsbot.store.SettingRepository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Рантайм-настройки поверх application.yml: меняются из панели и командами бота
 * (/pause, /resume, вкладка «Настройки») без перезапуска. Хранятся в таблице settings.
 */
@Service
public class RuntimeSettings {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSettings.class);

    public static final String PAUSED = "paused";
    public static final String PUBLISH_MODE = "publish.mode";       // admin | manual | auto
    public static final String VIDEO_ENABLED = "video.enabled";
    public static final String PASSPORT = "passport";              // оверрайд паспорта канала
    public static final String SOURCES_DISABLED = "sources.disabled";
    public static final String LAST_CYCLE_AT = "last.cycle.at";
    public static final String LAST_CYCLE_INFO = "last.cycle.info";

    private final SettingRepository repo;
    private final AppProperties props;

    public RuntimeSettings(SettingRepository repo, AppProperties props) {
        this.repo = repo;
        this.props = props;
    }

    @org.springframework.beans.factory.annotation.Value("${app.channel-signature:}")
    private String configuredSignature = "";

    @org.springframework.beans.factory.annotation.Value("${app.pilot.enabled:false}")
    private boolean pilot;
    @org.springframework.beans.factory.annotation.Value("${app.pilot.editor-chat-id:0}")
    private long pilotChat;
    @org.springframework.beans.factory.annotation.Value("${app.publish-enabled:false}")
    private boolean publishEnabled;

    public boolean pilot() { return pilot; }

    public boolean validPilot() {
        return pilot && !publishEnabled && pilotChat>0 && pilotChat==props.editorChatId()
                && "admin".equals(publishMode()) && "shadow".equals(get("ranker.news.mode"));
    }

    public String signature() {
        return configuredSignature.isBlank() ? "" : "\n\n" + configuredSignature.strip();
    }

    public String get(String name) {
        return repo.findById(name).map(Setting::getValue).orElse(null);
    }

    public void put(String name, String value) {
        Setting s = repo.findById(name).orElse(new Setting());
        s.setName(name);
        s.setValue(value);
        s.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        repo.save(s);
    }

    public void clear(String name) {
        repo.deleteById(name);
    }

    // ── Пауза (kill switch): публикация стоит, сбор продолжается ──

    public boolean isPaused() {
        return "true".equalsIgnoreCase(get(PAUSED));
    }

    public void setPaused(boolean paused) {
        put(PAUSED, paused ? "true" : "false");
        log.info("Публикация {}", paused ? "ПАУЗА (команда/панель)" : "возобновлена");
    }

    // ── Оверраиды конфига ──

    /** Эффективный режим публикации: рантайм-значение > application.yml */
    public String publishMode() {
        String v = get(PUBLISH_MODE);
        String mode = (v == null || v.isBlank()) ? props.publishMode() : v;
        return "manual".equalsIgnoreCase(mode) ? "manual" : "admin";
    }

    public void setPublishMode(String mode) {
        if (mode == null || (!mode.equals("admin") && !mode.equals("manual"))) {
            clear(PUBLISH_MODE);
        } else {
            put(PUBLISH_MODE, mode);
        }
    }

    /** Видео включено? Рантайм-значение > application.yml */
    public boolean videoEnabled() {
        String v = get(VIDEO_ENABLED);
        return v == null ? props.video().enabled() : "true".equalsIgnoreCase(v);
    }

    public void setVideoEnabled(Boolean enabled) {
        if (enabled == null) {
            clear(VIDEO_ENABLED);
        } else {
            put(VIDEO_ENABLED, enabled ? "true" : "false");
        }
    }

    /** Паспорт канала: отредактированный в панели > из application.yml */
    public String passport() {
        String v = get(PASSPORT);
        return (v == null || v.isBlank()) ? props.passport() : v;
    }

    public void setPassport(String passport) {
        if (passport == null || passport.isBlank()) {
            clear(PASSPORT);
        } else {
            put(PASSPORT, passport.strip());
        }
    }

    // ── Источники: временно отключённые доноры ──

    public List<String> disabledSources() {
        String v = get(SOURCES_DISABLED);
        if (v == null || v.isBlank()) {
            return List.of();
        }
        return Arrays.stream(v.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public void setSourceDisabled(String name, boolean disabled) {
        List<String> list = new ArrayList<>(disabledSources());
        if (disabled && !list.contains(name)) {
            list.add(name);
        } else if (!disabled) {
            list.remove(name);
        }
        put(SOURCES_DISABLED, String.join(",", list));
    }

    // ── Heartbeat циклов (для панели «Обзор») ──

    public void markCycle(String info) {
        put(LAST_CYCLE_AT, LocalDateTime.now(ZoneOffset.UTC).toString());
        if (info != null) {
            put(LAST_CYCLE_INFO, info);
        }
    }

    public String lastCycleAt() {
        return get(LAST_CYCLE_AT);
    }

    public String lastCycleInfo() {
        return get(LAST_CYCLE_INFO);
    }
}

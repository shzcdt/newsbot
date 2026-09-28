package ru.whattrump.newsbot.pipeline;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Дайджест «Главное за неделю» — ЭТАП 9 (после запуска основного конвейера) */
@Service
public class DigestService {

    private static final Logger log = LoggerFactory.getLogger(DigestService.class);

    public void runDigest() {
        // TODO ЭТАП 9: каскад — пре-ранкинг кластеров → шорт-лист 30–50 →
        //  LLM отбирает топ-7–10 → оформление → черновик редактору.
        //  Новости за неделю уже копятся в таблице news (TTL 10 дней).
        log.info("Дайджест пока не реализован (ЭТАП 9). Новости копятся в базе.");
    }
}

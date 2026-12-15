# newsbot — автопайплайн новостей для Telegram-канала

Полуавтоматический конвейер: **сбор новостей из Telegram-каналов → фильтрация → рерайт через LLM → мем-видео под тему → черновик редактору → публикация в канал** по кнопке.

Канал: [«О чём говорит Трамп?»](https://t.me/WhatTrumpTalking) — экономика, политика США/России, курьёзы. Тон: факты телеграфом, ирония — подбором материала.

> **Документ для людей и для ИИ-агентов.** Структура рассчитана на то, чтобы модель, получив ссылку на репозиторий, смогла самостоятельно разобраться в проекте и безопасно его менять. См. раздел [Карта для ИИ-агента](#карта-для-ии-агента).

---

## Как это работает

```
7 Telegram-каналов-доноров  (парсинг веб-превью t.me/s/<канал>, без API)
        │
        ▼  каждые 30 минут (крон, ингест — раз в час)
IngestService ──► TopicFilter (стоп-слова войны/рекламы) ──► sha256-дедуп ──► news (status=new)
        │
        ▼  CycleService: окно 14:00–16:00 МСК Пн–Пт, ≤3 поста за цикл
DedupService (эмбеддинги, опц.) ─► ранжирование: свежесть × вес источника, приоритет EN
        │
        ▼  на каждого кандидата
RewriteService (DeepSeek, по «паспорту канала») ─► FactValidator (LLM сверяет цифры)
        │
        ▼
VideoFinder (LLM придумывает поисковые запросы → yt-dlp ищет YouTube
              → фильтры 3–90 c, ≥1000 просмотров, ≤45 МБ → скачивает mp4)
        │
        ▼  не нашлось видео → og:image из статьи → совсем нет — текстом
Draft ─► Telegram-бот: черновик редактору [✅ Опубликовать | 🗑 Отклонить | ➕ Ещё]
        │ кнопка ✅
        ▼
Publisher ─► канал @WhatTrumpTalking (деградация без потери поста: видео → фото → текст)
```

**Ключевые свойства**

- **Editor-in-the-loop**: в режиме `admin` ничего не уходит в канал без явной кнопки; главный предохранитель — `app.publish-enabled: false` блокирует публикацию вообще.
- **Деградация носителя**: если Telegram не принял видео — фото, не принял фото — текст. Пост не теряется.
- **Защита от галлюцинаций**: FactValidator не пропускает рерайт, потерявший числа из оригинала.
- **Идемпотентная схема**: `schema.sql` с `CREATE TABLE IF NOT EXISTS` выполняется при каждом старте; `SchemaMigrator` добавляет колонки точечно.

## Стек

Java 21 · Spring Boot 3.5 · SQLite (один файл `data/newsbot.db`) · DeepSeek API · yt-dlp + ffmpeg · Docker Compose · xray (VLESS-прокси) на хосте.

## Структура репозитория

```
src/main/java/ru/whattrump/newsbot/
├── bot/          BotService (long polling, кнопки, команды), Publisher (публикация в канал)
├── config/       AppProperties (@ConfigurationProperties из application.yml), BotProxy (BOT_PROXY env)
├── image/        OgImageFetcher — вытаскивание og:image из статьи
├── ingest/       IngestService (сбор), TopicFilter (война/реклама), DedupService (семантический дедуп)
├── llm/          DeepSeekClient, RewriteService, FactValidator, EmbeddingClient
├── ops/          WindowScheduler (кроны), RuntimeSettings (тумблеры в БД), AlertService,
│                 BackupService (VACUUM INTO), SchemaMigrator, CliRunner
├── pipeline/     CycleService (главный цикл), DigestService (недельный дайджест)
├── source/       TelegramSourceReader (t.me/s), RssSourceReader (отключены, см. конфиг), SourceItem
├── store/        JPA-сущности + репозитории (news, drafts, own_posts, seen_hashes, settings)
├── video/        VideoFinder — мем-видео через yt-dlp
├── web/          DashboardController — веб-панель на :8080 (только localhost!)
└── util/         HashUtil
src/main/resources/   application.yml (ЕДИНСТВЕННЫЙ файл настроек), schema.sql, static/ (дашборд)
src/test/java/        TopicFilterTest, FactValidatorTest, TelegramSourceReaderTest
deploy/xray/          конфиг прокси-слоя (пример + ранбук)
compose.yaml          деплой бота (Docker)
Dockerfile            тонкий рантайм-образ: JRE 21 + yt-dlp + ffmpeg
.env.example          шаблон секретов (скопировать в .env)
```

## Быстрый старт (локально)

```bash
cp .env.example .env          # заполнить DEEPSEEK_API_KEY, BOT_TOKEN, EDITOR_CHAT_ID
mvn -DskipTests package       # сборка jar
java -jar target/newsbot-0.1.0.jar
```

Без `BOT_TOKEN` бот работает в standby: черновики печатаются в консоль. Дашборд: http://localhost:8080.
Нет прямого доступа к Telegram (РФ/корпоративная сеть) — задать `BOT_PROXY=socks5://host:port` или `http://…`.

## Деплой на сервер (Docker)

Сервер **без прямого доступа** к Telegram/YouTube/DeepSeek — весь заблокированный трафик идёт через локальный xray-прокси (см. [deploy/xray](deploy/xray)).

```bash
# 1. сборка jar на хосте (в рантайм-контейнере нет Maven)
mvn -DskipTests package

# 2. секреты
cp .env.example .env && nano .env

# 3. сборка образа и запуск (PROXY — для apt внутри сборки, см. Dockerfile)
docker compose build --build-arg PROXY=http://172.17.0.1:10809
docker compose up -d
```

`compose.yaml` делает: порт дашборда только на `127.0.0.1:18080`; volume `./data` (SQLite переживает пересборки); JVM-флаги и `HTTP_PROXY` для дочерних процессов (yt-dlp) направлены на хост-прокси `172.17.0.1:10809`; `mem_limit 1g`; `restart: unless-stopped`.

**Дашборд с локальной машины:** `ssh -L 18080:127.0.0.1:18080 user@server` → http://127.0.0.1:18080

## Конфигурация

Единственный файл настроек — `src/main/resources/application.yml`, правится без перекодировки:

| Секция | Что управляет |
|---|---|
| `app.sources` | каналы-доноры: `{type: telegram, url: <username>, weight, lang}`. RSS отключены (мусор), включаются раскомментированием |
| `app.war-keywords` / `ad-keywords` | железные стоп-фильтры (война — СТОП по паспорту канала; реклама erid и пр.) |
| `app.window` | рабочее окно публикации + `posts-per-cycle` |
| `app.cycle-cron` / `ingest-cron` / `digest-cron` / `backup-cron` | расписание |
| `app.publish-mode` | `admin` (по кнопке) / `manual` (присылает в личку) / `auto` (сразу в канал) |
| `app.publish-enabled` | 🔒 главный предохранитель: `false` = в канал не уходит НИЧЕГО |
| `app.video` | вкл/выкл мем-видео, лимиты длительности/просмотров/размера |
| `app.passport` | паспорт канала — вставляется в промпт рерайта (тон, длина, СТОП-темы) |
| `deepseek.*` | база API и модель (ключ — в `.env`) |

Ряд настроек переопределяется **в рантайме** через панель/бота — хранятся в таблице `settings`, переживают рестарт: пауза публикаций, режим публикации, вкл/выкл видео, отключение источников. Приоритет: runtime `settings` > `application.yml`.

## Эксплуатация

**Команды бота** (только от `editor-chat-id`): `🆕 Новый пост` — черновик из уже собранного; `🔍 Собрать новости` — полный цикл прямо сейчас (игнорирует окно); `/pause` `/resume` — пауза публикаций; `/status` — сводка.

**Вечерняя сводка** Пн–Пт 21:00 МСК: сколько опубликовано/отклонено за день.
**Бэкапы**: каждую ночь `VACUUM INTO` в `./backups`, хранить 14 последних.
**Логи**: `docker logs -f newsbot`. Алерты о падениях — сообщением редактору (анти-спам 30 мин).

## Прокси-слой (xray)

На хосте крутится отдельный контейнер `xray`: HTTP-инбаунд `10809` + SOCKS `10808`, наружу только localhost и docker-мост. Конфиг на сервере: `/mnt/data/xray/config.json`; шаблон — [deploy/xray/config.example.json](deploy/xray/config.example.json).

Текущая топология: **7 VLESS+xhttp outbounds** (Финляндия ×2, Швейцария ×2, Болгария ×3) под **балансером leastLoad** с fallback — блокировка одного IP у хостера не останавливает бот. Серверы берутся из VPN-подписки (клиент Happ): экспортировать JSON-конфиг сервера из приложения → перенести port/SNI/UUID → добавить outbound.

Ранбук прокси — [deploy/xray/README.md](deploy/xray/README.md): диагностика, тесты доступности с RU-хостинга, ротация серверов.

## Грабли, на которые уже наступали (не наступи ещё раз)

1. **`no such table: settings`** — `schema.sql` отстал от кода: сущность добавили, таблицу — нет. Правило: новая JPA-сущность → сразу `CREATE TABLE IF NOT EXISTS` в `schema.sql`.
2. **yt-dlp «молча» не находит видео** — в Dockerfile стояли пустые `ENV http_proxy=""`: пустая lowercase-переменная для Python значит «прокси выключен» и перекрывает `HTTP_PROXY` из compose. Правило: в рантайм-образе не сбрасывать прокси-ENV; yt-dlp проверять изнутри контейнера, а не с хоста.
3. **VLESS-сервер зачерноложен хостером (blackhole)** — бот-зомби: процесс жив, поллинг падает, алерты (шлющие через тот же мёртвый Telegram!) не доставляются. Диагноз: `curl -x http://127.0.0.1:10809 https://api.telegram.org` **с самого сервера**; кандидатов из подписки проверять TCP-коннектом тоже **с сервера** — RU-хостинг видит не то, что видно с ноута. Лечится ротацией outbounds (балансер).
4. **Диск на 94%** — скачанные mp4 после публикации не удаляются (утечка). Перед прогоном цикла проверять `df -h`; долгосрочно — roadmap п.2.
5. **409 Conflict от getUpdates** — два инстанса с одним `BOT_TOKEN`. Перед запуском на новой машине остановить старый (`docker compose down`).

## Roadmap (приоритетно)

1. **Осмысленный выбор видео**: yt-dlp не запрашивает заголовки (`%(title)s` отсутствует в `--print`) — «лучший» сейчас = максимум просмотров, релевантность теме не проверяется никем. План: собрать хиты всех запросов в пул → один LLM-вызов «какой ролик подсвечивает иронию этой новости?» → скачать победителя. Файл: `video/VideoFinder.java`.
2. **Удаление mp4 после публикации** + TTL-чистка `data/videos`. Файлы: `bot/Publisher.java`, `video/VideoFinder.java`.
3. **Dead-man switch**: пинг healthchecks.io из контейнера каждые 10 минут — узнаем о падении прокси/сервера пушем, а не через два дня.
4. **Курируемая библиотека мемов**: редактор одобряет пул роликов по тегам тем; YouTube — fallback для новых тем. Решает качество, скорость цикла и трафик разом.
5. **Обновление yt-dlp при сборке образа** (сейчас — замороженный бинарник; YouTube регулярно ломает старые версии yt-dlp).
6. **Переезд на зарубежную VPS** — исчезает весь прокси-слой со своим простоем.

## Карта для ИИ-агента

- **Тексты/тон постов** → `app.passport` в `application.yml` (не код!).
- **Источники** → `app.sources` там же. Канал должен быть публичным, с веб-превью `t.me/s/<name>`.
- **Логика цикла/очерёдность** → `pipeline/CycleService.java` (score, окно, приоритет EN).
- **Качество видео** → `video/VideoFinder.java`; см. roadmap п.1 — текущий выбор релевантности слепой.
- **Поле в БД** → сущность в `store/` + `schema.sql` (+ `SchemaMigrator` для существующих БД). `ddl-auto: none` — не включать.
- **Публикация** → `bot/Publisher.java`; `publish-enabled` не трогать без явного разрешения владельца.
- **Фильтры** → `ingest/TopicFilter.java` + списки в `application.yml`; тесты в `src/test`.
- **Прокси** → `deploy/xray/` (инфра), `config/BotProxy.java` (JVM → Telegram), прокси-ENV в `compose.yaml` (yt-dlp).
- **Секреты** — только `.env`, в git не попадают; перед коммитом проверять `git status`.
- Не поднимать второй инстанс с тем же `BOT_TOKEN` (409).
- Сборка: `mvn -DskipTests package`; тесты: `mvn test`; деплой: пересобрать jar на хосте → `docker compose up -d --build`.

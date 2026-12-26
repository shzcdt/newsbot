# Обновление NewsBot на Ubuntu

Выполняет владелец. Команды рассчитаны на Bash, Docker Engine с Compose v2 и доступ к Docker. Пример использует работающий контейнер newsbot, каталоги data и backups рядом со старым compose.yaml и отдельный каталог новой версии. Сохраните прежний каталог для отката. На чистом сервере пропустите блок остановки и копирования старой установки, создайте пустые каталоги. Не заменяйте конфигурацию xray.

## 1. Подготовка

Перенесите newsbot-2.0-rc1.tar.gz и файл .sha256 в домашний каталог. В одной оболочке выполните

```bash
set -euo pipefail
umask 077
cd "$HOME"
sha256sum -c newsbot-2.0-rc1.tar.gz.sha256
RC="$HOME/newsbot-2.0-rc1"
mkdir "$RC"
tar -xzf newsbot-2.0-rc1.tar.gz -C "$RC"
cd "$RC"
sha256sum -c SHA256SUMS
docker compose version
docker info >/dev/null
sudo apt-get update
sudo apt-get install -y openjdk-21-jdk-headless maven ffmpeg sqlite3 python3 curl openssl
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-$(dpkg --print-architecture)
export PATH="$JAVA_HOME/bin:$PATH"
mvn -version
NEWSBOT_TEST_MEDIA_TOOLS=1 mvn package
python3 -B scripts/test_rc.py
cp .env.example .env
chmod 600 .env
sed -i "s/^DASHBOARD_PASSWORD=.*/DASHBOARD_PASSWORD=$(openssl rand -hex 24)/" .env
mkdir -p data/approved backups
docker compose config -q
docker compose build newsbot
```

В архиве есть проверенный JAR. При отсутствии доступа к Maven используйте его после проверки SHA256SUMS и пропустите пересборку Java. Docker должен иметь доступ к базовому образу. В существующей сети HTTP-прокси xray доступен контейнерам по 172.17.0.1:10809. Проверьте адрес моста и доступность прокси. Compose использует его для apt, JVM и дочерних процессов, BOT_PROXY — для Telegram. Для сборки вне этой сети предусмотрен аргумент `--build-arg PROXY=`. Не отключайте прокси рабочего сервера. Не открывайте порт 18080 наружу.

## 2. Остановка, снимок и копия данных

Перед остановкой завершите модерацию, проверьте неизвестные результаты отправки. Не продолжайте при незавершённых списаниях или неясной публикации. Сохраните вывод проверки путей. Если каталоги отличаются, подставьте реальные пути. Команда build меняет тег newsbot:local, поэтому сохраняйте образ по ID работающего контейнера.

```bash
OLD=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' newsbot)
test -n "$OLD" && test "$OLD" != "$RC" || exit 1
docker inspect -f '{{range .Mounts}}{{println .Source .Destination}}{{end}}' newsbot
test "$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/app/data"}}{{.Source}}{{end}}{{end}}' newsbot)" = "$OLD/data"
test -f "$OLD/data/newsbot.db"
SNAP="$HOME/newsbot-before-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir "$SNAP"
printf '%s\n' "$OLD" > "$SNAP/old-path"
docker image tag "$(docker inspect -f '{{.Image}}' newsbot)" newsbot:before-rc1
docker image save newsbot:before-rc1 | gzip > "$SNAP/image.tar.gz"
(cd "$OLD" && docker compose stop newsbot)
test "$(docker inspect -f '{{.State.Running}}' newsbot)" = false
sudo tar -C "$OLD" -czf - data .env compose.yaml > "$SNAP/private.tar.gz"
tar -tzf "$SNAP/private.tar.gz" >/dev/null
(cd "$SNAP" && sha256sum *.gz > SHA256SUMS && sha256sum -c SHA256SUMS)
sudo cp -a "$OLD/data/." "$RC/data/"
sudo sqlite3 data/newsbot.db 'PRAGMA integrity_check; SELECT count(*) FROM news; SELECT count(*) FROM drafts; SELECT count(*) FROM own_posts;'
(cd "$OLD" && docker compose rm -f newsbot)
printf 'SNAP=%s\n' "$SNAP"
```

Сохраните путь SNAP и защищённую внешнюю копию снимка. Архив содержит секреты. При ошибке до удаления контейнера запустите старый только после проверки, что новый остановлен. Старый .env не переносите автоматически. При первичной установке на пустой машине пропустите весь этот блок.

## 3. Миграция и безопасный старт

Оставьте токены пустыми, все бюджеты нулевыми, APP_PUBLISH_ENABLED=false и расписания выключенными. Учтите возможные изменения переменных окружением оболочки. Проверьте их перед стартом.

```bash
cd "$RC"
unset APP_PUBLISH_ENABLED
docker compose run --rm --no-deps newsbot --spring.main.web-application-type=none --init-pilot-db --bot.token= --deepseek.api-key= --app.publish-enabled=false
sudo sqlite3 data/newsbot.db 'PRAGMA integrity_check; PRAGMA foreign_key_check; SELECT max(version) FROM schema_versions; SELECT count(*) FROM news; SELECT count(*) FROM drafts; SELECT count(*) FROM own_posts; SELECT name,value FROM settings WHERE name IN ("publish.mode","ranker.news.mode");'
sudo python3 scripts/legacy_cards.py data/newsbot.db > "$HOME/newsbot-legacy.tsv"
wc -l "$HOME/newsbot-legacy.tsv"
```

Ожидаются ok, пустой список нарушений, V15 и сохранённые числа записей. При расхождении остановитесь и выполните ROLLBACK.md. При наличии auto или активного ранкера оставьте отправку и бюджеты выключенными, смените настройки в панели на admin и off. Старые сообщения не получают новые токены автоматически. Список содержит ID черновика, новости и признак сверки. Сначала сверьте канал и журнал, особенно check_publication. Старые кнопки недействительны. Архивные карточки оставьте в истории. Для проверенного сюжета в режиме admin отправьте боту в личку `/reissue 123 checked`, заменив 123 на ID черновика. Команда однократно создаёт текстовую карточку без старого медиа для новости со статусом sent. При неопределённой доставке сначала сверьте чат. Команда `/recover 123 checked` закрывает зависшую ревизию без повторной отправки.

```bash
docker compose up -d --no-build newsbot
docker compose ps
docker compose logs --tail=50 newsbot
curl --retry 10 --retry-connrefused --retry-delay 2 -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18080/
curl -fsS -u editor http://127.0.0.1:18080/api/editorial/overview >/dev/null
```

Ожидайте 401 без пароля и успешный ответ после ввода пароля из локального .env. С рабочей машины выполните `ssh -N -L 18080:127.0.0.1:18080 user@server`, откройте http://127.0.0.1:18080 и войдите как editor. Проверьте семь вкладок, запрет публикации и режимы. Выполните `docker compose restart newsbot` и повторите проверку. Периодическое резервирование SQLite не заменяет полного снимка медиа и конфигурации.

## 4. Отдельный допуск интеграций

До закрытия блокеров оставьте стенд изолированным. Дальнейшие изменения вносите в .env с последующим `docker compose up -d --force-recreate newsbot`. Проверьте BOT_TOKEN и EDITOR_CHAT_ID на отдельном пилоте с приватным адресатом. Не совмещайте два процесса одного бота. Для профиля используйте раздел настроек и активируйте согласованную версию. Учитывается профиль, доступный до публикации новости.

После отдельного согласования расходов задайте DEEPSEEK_API_KEY, общие и модульные дневные и месячные пределы в микро-USD. Не обнуляйте накопленный реестр при смене копий. Для ассоциаций и видео нужны APP_V2_ASSOCIATIONS_PREVIEW и APP_V2_VIDEO_SEMANTIC. News Ranker оставьте off, при проверке качества допустим только shadow. Для YouTube задайте YOUTUBE_API_KEY и APP_V2_YOUTUBE_METADATA=true. Для Steadyfetch нужны APIFY_TOKEN, APP_V2_TIKTOK_ENABLED и согласованный APP_V2_APIFY_LIMIT_MICROUSD. Минимальный резерв одного запуска 50000. Новый запуск не согласован. Расписания берите из application.yml только после проверки частоты и бюджета. Публикация остаётся выключенной.

### Получение разрешённых TikTok

Поставщик передаёт доверенный JSON-массив разрешений. Для каждого объекта нужны строки id (цифры), caption, tags, proof (номер разрешения), sha256 (64 строчные hex-цифры точного MP4), целые seconds и until_ms (UTC Unix в миллисекундах), логические download, audio, telegram, publish со значением true. Сверьте права и происхождение манифеста. В остановленной копии выполните

```bash
sudo python3 scripts/tiktok_rights.py data/newsbot.db /secure/rights.json
sudo python3 scripts/tiktok_rights.py data/newsbot.db /secure/rights.json --apply
```

Импорт добавляет только новые ID, конфликт откатывает пакет. При APP_V2_TIKTOK_DOWNLOAD=true и совпадении разрешённого ID бот сам вызывает yt-dlp по канонической ссылке без cookie, сверяет SHA-256, H.264 и длительность 3–200 секунд через ffprobe и сохраняет файл в data/approved. При изменении байтов, отсутствии прав, закрытом доступе или отказе загрузки используйте резерв YouTube, локальный файл с действующими правами или текст. Ссылка не подтверждает права. Clockworks в релизе не вызывается.

### Ручной учёт неопределённого запроса

На остановленной пилотной копии V15 после резервного копирования выполните `python3 scripts/pilot_budget.py /secure/pilot.db`. Только по отдельному решению владельца для конкретного video-вызова выполните

```bash
python3 scripts/estimate_video.py /secure/pilot.db "$OPERATION" 7560 --approval "$APPROVAL" --apply
sqlite3 /secure/pilot.db 'SELECT operation,reserved,approval FROM usage_estimates; SELECT sum(coalesce(actual,reserved)) FROM api_usage WHERE provider LIKE "deepseek%";'
```

OPERATION — точный идентификатор из списка, APPROVAL — основание и дата согласования. ESTIMATE сохраняет весь резерв в лимитах и разрешает следующую операцию. actual остаётся NULL, строка по-прежнему видна в списке сверки. При получении выписки используйте `python3 scripts/pilot_budget.py /secure/pilot.db --provider deepseek-video --operation "$OPERATION" --actual "$MICROUSD" --reference "$REFERENCE" --apply`. Оценка останется в истории. Повторный запуск исходной операции запрещён.

# Откат NewsBot 2.0 RC1

При ошибке миграции, несовпадении числа записей, неверном адресате или непонятном результате внешнего вызова остановите новый процесс. Откат возвращает прежний образ и прежний каталог данных. Старое приложение нельзя подключать к V15.

## Остановка и сверка

В новой оболочке задайте SNAP равным пути из DEPLOYMENT.md. Для старого контейнера, ещё не удалённого на шаге подготовки, не создавайте второй экземпляр.

```bash
set -euo pipefail
umask 077
RC="$HOME/newsbot-2.0-rc1"
: "${SNAP:?Задайте путь к каталогу снимка}"
OLD=$(cat "$SNAP/old-path")
test "$OLD" != "$RC"
(cd "$SNAP" && sha256sum -c SHA256SUMS)
cd "$RC"
docker compose stop newsbot
docker compose rm -f newsbot
sudo tar -czf - data > "$SNAP/rc-stopped-$(date -u +%s).tar.gz"
sudo sqlite3 data/newsbot.db 'SELECT state,count(*) FROM publication_intents GROUP BY state; SELECT provider,count(*) FROM api_usage WHERE actual IS NULL GROUP BY provider;'
```

Если миграция не завершилась и таблицы отсутствуют, проверьте журнал запуска. Если появились новые сообщения, расходы или решения, сохраните новую базу, сверьте их с Telegram и провайдером до возобновления. Восстановление старого снимка не отменяет внешних действий. Не повторяйте отправку с неизвестным результатом. Остановленный стенд без прежней установки оставьте выключенным.

## Возврат прежней установки

Прежний каталог должен оставаться неизменным. Проверьте прежний .env без вывода секретов, запрет публикации и автоматических заданий согласно прежней версии. При повреждении каталога сначала распакуйте снимок в отдельный пустой каталог, проверьте его и восстанавливайте data целиком вместе с файлами WAL. Не смешивайте поколения базы.

```bash
CHECK=$(mktemp -d)
sudo tar -xzf "$SNAP/private.tar.gz" -C "$CHECK"
sudo diff -qr "$CHECK/data" "$OLD/data"
sudo sqlite3 "$CHECK/data/newsbot.db" 'PRAGMA integrity_check; SELECT count(*) FROM news; SELECT count(*) FROM drafts; SELECT count(*) FROM own_posts;'
gzip -dc "$SNAP/image.tar.gz" | docker image load
docker image tag newsbot:before-rc1 newsbot:local
cd "$OLD"
docker compose config -q
docker compose up -d --no-build --pull never newsbot
docker compose ps
docker compose logs --tail=40 newsbot
```

При расхождении diff остановитесь и выясните причину. После сверки защитите или удалите временную распаковку CHECK с секретами. Не совмещайте два процесса одного бота. Для сохранения информации о новой версии оставьте архив rc-stopped отдельно. Встроенный ежедневный бэкап охватывает SQLite, для возврата медиа требуется полный снимок data.

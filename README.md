# NewsBot 2.0 RC1

Редактор Telegram на Java 21, Spring Boot 3.5.5 и SQLite. Сбор, дедупликация, черновик, проверка фактов, подбор мема, редакторская карточка и отдельное подтверждение публикации. Модель приложения — DeepSeek Flash. EXP01 закрыт.

Начните с [развёртывания на Ubuntu](DEPLOYMENT.md). Перед переключением проверьте [чек-лист](FINAL_CHECKLIST.md), [ограничения](RELEASE_NOTES.md) и [откат](ROLLBACK.md). Встроенная версия Maven 0.1.0 сохранена ради совместимости имени JAR.

## Локальная приёмка

В чистой копии с JDK 21, Maven 3.9, Python 3, Node, FFmpeg и ffprobe выполните

```bash
NEWSBOT_TEST_MEDIA_TOOLS=1 mvn -o package
python3 -B scripts/test_rc.py
node scripts/check-panel.mjs
docker compose --env-file .env.example config --no-env-resolution -q
```

Первое наполнение кеша Maven требует доступа к репозиторию зависимостей. Не запускайте clean в каталоге с пилотными данными в target. Секреты не помещайте в образ, исходники или журналы. Java без Compose не читает .env автоматически.

## Эксплуатация

Храните SQLite в data/newsbot.db, разрешённые MP4 в data/approved, резервные копии в backups. Один процесс на базу и на токен. Панель доступна через SSH и Basic Auth с логином editor. Пароль обязателен. Запись настроек требует заголовка X-NewsBot-Action со значением 1 и того же origin. Режимы и паузы из settings переживают перезапуск. Без профиля, положительных лимитов и флагов коммерческие этапы V2 не запускаются. Подробности допуска источников и обработки неизвестных расходов приведены в DEPLOYMENT.md.

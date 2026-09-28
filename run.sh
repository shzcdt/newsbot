#!/bin/bash
# ============================================================
#  newsbot — запуск
#  ./run.sh                  обычный режим (бот + планировщик)
#  ./run.sh --ingest         разово собрать новости в базу и выйти
#  ./run.sh --run-once       разово полный цикл (сбор+рерайт+черновики)
#  ./run.sh --bootstrap-own  заполнить own_posts историей канала
# ============================================================
cd "$(dirname "$0")"

# Каталоги для базы и бэкапов
mkdir -p data backups

# Ключи из .env
if [ -f .env ]; then
  set -a
  source .env
  set +a
fi

MVN=$(ls tools/apache-maven-*/bin/mvn 2>/dev/null | head -1)
JAR=$(ls target/newsbot-*.jar 2>/dev/null | grep -v original | head -1)

if [ -z "$JAR" ]; then
  echo "Собираю проект (первый раз может занять пару минут)..."
  "$MVN" -q -DskipTests package || exit 1
  JAR=$(ls target/newsbot-*.jar | grep -v original | head -1)
fi

exec java -jar "$JAR" "$@"

#!/bin/bash
# Запустить бота: ./start.sh
cd "$(dirname "$0")"
mkdir -p data backups

if pgrep -f "newsbot-0.1.0.jar" >/dev/null; then
  echo "🤖 Бот уже работает. Состояние: ./status.sh"
  exit 0
fi

nohup ./run.sh > bot.log 2>&1 &
echo "🤖 Бот запускается… через 10–15 секунд проверьте: ./status.sh"
echo "   Лог работы: bot.log"

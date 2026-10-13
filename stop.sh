#!/bin/bash
# Остановить бота: ./stop.sh
# Остановить бота + разметку картинок: ./stop.sh all
cd "$(dirname "$0")"

if pgrep -f "newsbot-0.1.0.jar" >/dev/null; then
  pkill -f "newsbot-0.1.0.jar"
  echo "🤖 Бот остановлен (штатно, без потери данных)"
else
  echo "Бот и так не запущен"
fi

if [ "$1" = "all" ]; then
  pkill -f "tag_db.py" 2>/dev/null && echo "🏷 Разметка картинок остановлена"
  pkill -f "tag_style.py" 2>/dev/null
fi

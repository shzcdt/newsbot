#!/bin/bash
# ═══════════════════════════════════════════
#  СТАТУС NEWSBOT — одной командой: ./status.sh
# ═══════════════════════════════════════════
cd "$(dirname "$0")"

echo "════════════ СТАТУС NEWSBOT ════════════"

# 1. Бот
BOT_PID=$(ps aux | grep "newsbot-0.1.0.jar" | grep -v grep | awk '{print $2}' | head -1)
if [ -n "$BOT_PID" ]; then
  UPTIME=$(ps -o etime= -p "$BOT_PID" | tr -d ' ')
  echo "🤖 Бот:        работает (PID $BOT_PID, аптайм $UPTIME)"
else
  echo "🤖 Бот:        ❌ НЕ ЗАПУЩЕН   (запуск: ./run.sh)"
fi

# 2. Ollama (локальная ИИ)
if curl -s --max-time 3 localhost:11434/api/tags >/dev/null 2>&1; then
  MODELS=$(curl -s --max-time 5 localhost:11434/api/tags 2>/dev/null | python3 -c "
import json,sys
try:
    m = json.load(sys.stdin)
    print(', '.join(x['name'] for x in m.get('models', [])) if m.get('models') else 'моделей нет')
except Exception:
    print('—')")
  echo "🧠 Ollama:     работает (в памяти: ${MODELS:-—})"
else
  echo "🧠 Ollama:     ❌ не запущен   (запуск: ollama serve &)"
fi

# 3. Разметка картинок
TAG_PID=$(ps aux | grep tag_style | grep -v grep | awk '{print $2}' | head -1)
TOTAL=$(ls style_study/raw 2>/dev/null | wc -l | tr -d ' ')
DONE=$(python3 -c "import json; print(len(json.load(open('style_study/tags.json'))))" 2>/dev/null || echo 0)
if [ -n "$TAG_PID" ]; then
  echo "🏷 Разметка:   идёт (PID $TAG_PID): $DONE из $TOTAL"
else
  echo "🏷 Разметка:   не запущена (готово: $DONE из $TOTAL)"
fi

# 4. База: новости и черновики
python3 - <<'EOF'
import sqlite3, os
db = 'data/newsbot.db'
if os.path.exists(db):
    try:
        c = sqlite3.connect(db)
        news = c.execute("select count(*) from news").fetchone()[0]
        stat = c.execute("select status, count(*) from drafts group by status").fetchall()
        stat_s = ", ".join(f"{s}: {n}" for s, n in stat) or "нет"
        print(f"🗄 База:       новостей {news}; черновики — {stat_s}")
    except Exception as e:
        print(f"🗄 База:       ошибка чтения: {e}")
else:
    print("🗄 База:       файл не найден")
EOF

# 5. Предохранитель публикации
LOCK=$(grep "publish-enabled:" src/main/resources/application.yml 2>/dev/null | awk '{print $2}')
if [ "$LOCK" = "false" ]; then
  echo "🔒 Публикация: ЗАБЛОКИРОВАНА (в канал ничего не уходит)"
else
  echo "🔓 Публикация: разрешена (кнопка → подтверждение → канал)"
fi

echo "════════════════════════════════════════"

# Прокси-слой xray

Бот живёт на RU-хостинге без доступа к api.telegram.org / youtube.com / api.deepseek.com напрямую.
Весь заблокированный трафик идёт через локальный xray → VLESS-серверы из VPN-подписки.

## Топология

```
[newsbot-контейнер] --HTTP_PROXY/JAVA_OPTS--> 172.17.0.1:10809 (docker-мост)
[xray-контейнер]  http-in :10809 / socks-in :10808  ──►  balancer leastLoad ──► 7 × VLESS+xhttp:
   Финляндия ×2 (fl2.edgeport.cloud) · Швейцария ×2 (swo1/swo3.nexfile.net) · Болгария ×3 (bl2/bl3.nexfile.net)
```

- Конфиг на сервере: `/mnt/data/xray/config.json` (правится от пользователя `shiz`, без sudo).
- Контейнер: `dockerhub.timeweb.cloud/teddysun/xray:latest`, `restart: unless-stopped`, compose в `/mnt/data/xray/docker-compose.yml`.
- Пример конфига (без секретов): [config.example.json](config.example.json).
- Перед правками: `cp /mnt/data/xray/config.json /mnt/data/xray/config.json.bak-$(date +%F)`.

## Секреты

UUID VLESS (`users[0].id`) — секрет подписки. В git не коммитится (пример — с `YOUR-VLESS-UUID`).
URL подписки (Happ) — тоже секрет; серверы из неё обновляются продавцом, старый IP может умереть в любой день.

## Диагностика «бот лежит» (по порядку)

```bash
# 1. Прокси вообще жив? (С САМОГО СЕРВЕРА, не с ноута)
curl -s -m 10 -x http://127.0.0.1:10809 -o /dev/null -w "%{http_code}\n" https://api.telegram.org
#   302/200 = жив. 000/timeout = мёртв → шаг 2.

# 2. Какой outbound выбран и куда идёт трафик
docker logs xray --tail 20
#   accepted //api.telegram.org:443 [http-in -> proxy-XXX] — видно выбранный сервер

# 3. TCP-доступность каждого сервера подписки С СЕРВЕРА (RU-хостинг видит не всё!)
for t in "IP1 443" "IP2 4443" ...; do
  ip=${t% *}; port=${t#* }
  timeout 6 bash -c "echo > /dev/tcp/$ip/$port" 2>/dev/null && echo "$ip:$port OK" || echo "$ip:$port FAIL"
done

# 4. Конфиг валиден? (частая ошибка: leastLoad без burstObservatory)
docker logs xray --tail 5   # "not all dependencies are resolved" = ошибка конфига

# 5. После правки конфига
docker restart xray && sleep 4 && docker logs xray --tail 3
```

## Ротация сервера (умер IP → добавить новый из подписки)

1. В клиенте Happ: свайп по серверу → иконка «поделиться» → **JSON** (или «В буфер обмена» для `vless://`).
2. Из JSON взять: `address`, `port`, `users[0].id` (UUID), `streamSettings` целиком (network/security/SNI/path).
3. Проверить TCP с сервера (шаг 3 выше). Недоступен — взять другой.
4. Добавить outbound в `/mnt/data/xray/config.json`, тег `proxy-<geo><n>` (балансер ловит префикс `proxy-`).
5. `docker restart xray`, повторить шаг 1 диагностики.

## История инцидентов

- **2026-11-29 ~18:43 UTC**: единственный вшитый VLESS-сервер (179.254.190.197:9617) перестал быть доступен с RU-хостинга (blackhole на стороне хостера; IP жив — проверено извне). Бот-зомби 2 суток: 1042 подряд неудачных поллинга, алерты не доставались (шли через тот же мёртвый прокси). Вылечено пулом из 7 серверов + leastLoad-балансером с fallback.
- **2026-12-10**: прокси-слой пересобран из актуальной подписки Happ; все 7 кандидатов доступны; Telegram 302/0.5s, YouTube 200/1.3s.

## Урок

Единственный вшитый endpoint — точка отказа всей системы. Подписка ценна именно списком: держать ≥5 серверов разных провайдеров под балансером. Внешний dead-man-switch (healthchecks.io) — в roadmap бота, т.к. алерты через сам Telegram не доставляются при мёртвом прокси.

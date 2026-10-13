#!/bin/sh
# Per-endpoint handshake test: resolve endpoint to IP first, then measure transfer/handshake
for f in WARPv1_68 WARPv1_92 nlWARPv1_42; do
    ep=$(grep -m1 '^Endpoint' "/mnt/data/warp/$f.conf" | awk '{print $3}')
    host="${ep%%:*}"; port="${ep##*:}"
    ip=$(getent ahostsv4 "$host" | awk '{print $1; exit}')
    echo "===== $f: $host:$port -> $ip:$port ====="
    if [ -z "$ip" ]; then echo "DNS resolve FAILED on host"; continue; fi
    sed "s|^Endpoint = .*|Endpoint = $ip:$port|" "/mnt/data/warp/$f.conf" > "/mnt/data/warp/tmp-$f.conf"
    chmod 600 "/mnt/data/warp/tmp-$f.conf"
    name="awgtest-$f"
    docker rm -f "$name" >/dev/null 2>&1
    docker run -d --name "$name" --cap-add NET_ADMIN --device /dev/net/tun \
        -v "/mnt/data/warp/tmp-$f.conf":/etc/amnezia/awg/awg0.conf:ro \
        warp-awg:local >/dev/null || { echo "container start FAILED"; continue; }
    sleep 30
    docker exec "$name" sh -c "awg show awg0 | grep -E 'endpoint:|transfer:|latest handshake'" 2>&1
    docker exec "$name" sh -c "curl -4 -m 10 --resolve api.telegram.org:443:149.154.166.110 -sI -o /dev/null -w 'TG_v4: http=%{http_code} time=%{time_total}s\n' https://api.telegram.org" 2>&1
    docker rm -f "$name" >/dev/null 2>&1
done

#!/bin/sh
# Try each WARP conf: handshake + curl to api.telegram.org from inside tunnel
for f in WARPv1_68 WARPv1_92 nlWARPv1_42; do
    name="awgtest-$f"
    docker rm -f "$name" >/dev/null 2>&1
    docker run -d --name "$name" --cap-add NET_ADMIN --device /dev/net/tun \
        -v "/mnt/data/warp/$f.conf":/etc/amnezia/awg/awg0.conf:ro \
        warp-awg:local >/dev/null
    sleep 25
    echo "===== $f ====="
    docker exec "$name" sh -c "
        awg show awg0 2>/dev/null | grep -E 'interface|latest handshake|transfer' ;
        getent hosts api.telegram.org | head -n1 ;
        curl -m 12 -sI -o /dev/null -w 'TG: http=%{http_code} time=%{time_total}s\n' https://api.telegram.org ;
        curl -m 12 -s -o /dev/null -w 't.me: http=%{http_code} time=%{time_total}s\n' https://t.me/s/whattrump
    " 2>&1
    docker rm -f "$name" >/dev/null 2>&1
done

#!/bin/sh
# AmneziaWG client (kernel module "amneziawg") inside a container.
# Applied via ip link + awg setconf directly (awg-quick is fragile here).
# Watchdog: no handshake within 180s or stale > 300s -> exit 1 -> docker restarts us.
set -e

CONF="${AWG_CONF:-/etc/amnezia/awg/awg0.conf}"
IFACE="${AWG_IFACE:-awg0}"
MTU="${AWG_MTU:-1280}"

ADDR="$(awk -F'=' '/^Address/{n=split($2,a,","); print a[1]; exit}' "$CONF" | tr -d ' ')"
[ -n "$ADDR" ] || { echo "[warp-awg] FATAL: no Address in $CONF"; exit 1; }

echo "[warp-awg] up: $CONF (iface $IFACE, addr $ADDR, mtu $MTU)"

ip link add "$IFACE" type amneziawg
grep -vE '^(Address|DNS|MTU)[ ]*=' "$CONF" > /tmp/awg-clean.conf
awg setconf "$IFACE" /tmp/awg-clean.conf
ip address add "$ADDR" dev "$IFACE"
ip link set dev "$IFACE" mtu "$MTU"
ip link set up "$IFACE"

# kernel routes for AllowedIPs so those packets actually enter the tunnel
# (cryptokey routing alone does not steer packets; this netns only, host untouched)
awk -F' = ' '/^AllowedIPs/{print $2}' "$CONF" | tr ',' '\n' | tr -d ' ' | \
while read -r net; do
    [ -n "$net" ] && ip route replace "$net" dev "$IFACE" 2>/dev/null || true
done

echo "[warp-awg] $IFACE is up"

# kick the handshake: 1.1.1.1 is inside AllowedIPs (1.0.0.0/9)
ip route replace 1.1.1.1/32 dev "$IFACE" 2>/dev/null || true
ping -c 1 -W 3 -I "$IFACE" 1.1.1.1 >/dev/null 2>&1 || true

start=$(date +%s)
last=""
while :; do
    hs=$(awg show "$IFACE" 2>/dev/null | awk '/latest handshake/{print $3; exit}')
    now=$(date +%s)
    if [ -n "$hs" ] && [ "$hs" -gt 0 ]; then
        last=$hs
    fi
    if [ -n "$last" ] && [ $((now - last)) -gt 300 ]; then
        echo "[warp-awg] handshake stale > 300s, restarting"
        exit 1
    fi
    if [ -z "$last" ] && [ $((now - start)) -gt 180 ]; then
        echo "[warp-awg] no handshake within 180s, restarting"
        exit 1
    fi
    sleep 30
done

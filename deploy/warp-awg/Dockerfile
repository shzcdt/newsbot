FROM amneziavpn/amneziawg-go:3.1.20260828
RUN apk add --no-cache curl openresolv
COPY entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh
ENTRYPOINT ["/entrypoint.sh"]

# Тонкий образ newsbot: jar собирается на хосте (mvn -DskipTests package),
# сюда кладём только рантайм + yt-dlp/ffmpeg для мем-видео.
#
# На сервере без прямого интернета собирать так:
#   docker compose build --build-arg PROXY=http://172.17.0.1:10809
# (на машине с обычным интернетом: просто docker compose build)
FROM eclipse-temurin:21-jre

ARG PROXY=""
RUN http_proxy="$PROXY" https_proxy="$PROXY" apt-get update && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*

# yt-dlp — standalone-бинарь, python не нужен
COPY tools/yt-dlp-linux /usr/local/bin/yt-dlp
RUN chmod +x /usr/local/bin/yt-dlp

WORKDIR /app
COPY target/newsbot-0.1.0.jar app.jar
ENV JAVA_OPTS=""
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]

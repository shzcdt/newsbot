FROM eclipse-temurin:21-jre
ARG PROXY=""
RUN export http_proxy="$PROXY" https_proxy="$PROXY" && apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg yt-dlp \
    && ffprobe -version && yt-dlp --version && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY target/newsbot-0.1.0.jar app.jar
COPY scripts/tiktok-index.py scripts/tiktok-index.py
ENV JAVA_OPTS=""
ENTRYPOINT ["sh", "-c", "set -f; exec java $JAVA_OPTS -jar app.jar \"$@\"", "newsbot"]

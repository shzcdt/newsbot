FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
ENV JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true
# settings.xml: зеркало central (см. комментарий внутри)
COPY settings.xml /root/.m2/settings.xml
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/newsbot-*.jar app.jar
# JAVA_OPTS для тюнинга памяти: -XX:MaxRAMPercentage=60
ENV JAVA_OPTS=""
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]

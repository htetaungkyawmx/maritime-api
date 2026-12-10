# The Java API. Built inside Docker, so only Docker is needed on the machine.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
# the tests need a database of their own; run them with "mvn test" outside Docker
RUN mvn -q -B package -DskipTests && cp target/maritime-api-*.jar /src/app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 maritime && mkdir -p /data && chown maritime /data
USER maritime
WORKDIR /app
COPY --from=build /src/app.jar app.jar
# inside the container it must listen on all addresses; compose publishes it on 127.0.0.1 only
ENV SERVER_ADDRESS=0.0.0.0 UPLOAD_DIR=/data/uploads FIRST_LOGIN_FILE=/data/first-login.txt
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]

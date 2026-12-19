# --- Build ---
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
RUN chmod +x gradlew && ./gradlew --no-daemon -q dependencies > /dev/null
COPY src ./src
RUN ./gradlew --no-daemon installDist

# --- Laufzeit ---
FROM eclipse-temurin:21-jre
RUN useradd --system --no-create-home familie
WORKDIR /app
COPY --from=build /src/build/install/familienkalender-api /app
USER familie
EXPOSE 8080
ENV JAVA_OPTS="-Xmx256m"
ENTRYPOINT ["/app/bin/familienkalender-api"]

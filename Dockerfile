# Multi-stage build: compile with Maven, run on a slim JRE.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
# Maven Central answers HTTP 429 to busy CI runners now and then: retry with a pause instead of failing the build.
RUN for i in 1 2 3 4 5; do mvn -q -B dependency:go-offline && exit 0; echo "dependency download failed (attempt $i), waiting"; sleep $((i*45)); done; exit 1
COPY src ./src
RUN mvn -q -B clean package -DskipTests

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=build /build/target/document-submission-service-exec.jar app.jar

# Data directory for the H2 file-based database — mount this as a volume so
# the audit log survives container restarts/recreation, not just JVM restarts.
RUN mkdir -p /app/data
VOLUME ["/app/data"]

EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]

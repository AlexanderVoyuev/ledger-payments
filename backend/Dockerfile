# One recipe for every service: docker build --build-arg SERVICE=ledger-service .
FROM eclipse-temurin:25-jdk AS build
ARG SERVICE
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle,sharing=locked ./gradlew --no-daemon ":${SERVICE}:bootJar"

FROM eclipse-temurin:25-jre
ARG SERVICE
COPY --from=build /src/${SERVICE}/build/libs/${SERVICE}.jar /app.jar
USER 1000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]

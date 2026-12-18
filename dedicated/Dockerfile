# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /project
COPY gradlew gradle.properties settings.gradle.kts build.server.gradle.kts ./
COPY gradle/ gradle/
COPY game-core/build.gradle.kts game-core/
COPY game-core/src/main/ game-core/src/main/
COPY protocol/build.gradle.kts protocol/
COPY protocol/src/main/ protocol/src/main/
COPY authority/build.gradle.kts authority/
COPY authority/src/main/ authority/src/main/
COPY transport/build.gradle.kts transport/
COPY transport/src/main/ transport/src/main/
COPY simulation/build.gradle.kts simulation/
COPY dedicated/build.gradle.kts dedicated/
COPY dedicated/src/main/ dedicated/src/main/
RUN sh gradlew --no-daemon -PserverOnly=true :dedicated:installDist

FROM eclipse-temurin:21-jre-jammy
WORKDIR /opt/camera-match
COPY --from=build /project/dedicated/build/install/dedicated/ ./
ENV CAMERA_MATCH_BIND=0.0.0.0 CAMERA_MATCH_PORT=8443
EXPOSE 8443/tcp
USER 10001:10001
ENTRYPOINT ["/opt/camera-match/bin/dedicated"]

FROM eclipse-temurin:25-jdk-noble@sha256:92587adbac1fd834b99eec8f7730ea84cd31e950f298655c43097f156a5583ca

ENV DISABLE_REMOTE_BUILD_CACHE=1

COPY . /src
WORKDIR /src

RUN ./gradlew --no-daemon --max-workers=2 \
    -Porg.gradle.java.installations.auto-download=false build

ADD https://raw.githubusercontent.com/open-telemetry/.github/main/SECURITY.md /src/.oss-scanner/security-policy.md

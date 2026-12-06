# syntax=docker/dockerfile:1.7
FROM clojure:temurin-25-tools-deps AS build
WORKDIR /src
COPY deps.edn build.clj ./
RUN --mount=type=cache,target=/root/.m2 clojure -P && clojure -T:build clean
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 clojure -T:build uber

FROM eclipse-temurin:25-jre
RUN groupadd --system pix && useradd --system --gid pix --home /app pix
WORKDIR /app
COPY --from=build /src/target/pix-brcode.jar ./pix-brcode.jar
USER pix
EXPOSE 8070
ENV PORT=8070 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# A imagem JRE não traz curl: o healthcheck fala HTTP direto pelo /dev/tcp do bash.
HEALTHCHECK --interval=5s --timeout=3s --start-period=30s --retries=12 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8070 && printf 'GET /health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && head -n1 <&3 | grep -q ' 200 '"]
ENTRYPOINT ["java", "-jar", "/app/pix-brcode.jar"]

# Build context = thư mục gốc repo (xem docker-compose.yml): docker build -f backend/Dockerfile .
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY backend/pom.xml backend/pom.xml
RUN mvn -q -f backend/pom.xml dependency:go-offline
COPY backend/src backend/src
# content/ cần có ở đây để test "nội dung thật" (ContentParserTest) chạy được khi bạn bật test.
# Mặc định bỏ qua test trong image build để build không phụ thuộc test; chạy `mvn test` riêng (xem README).
COPY content content
RUN mvn -q -f backend/pom.xml package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /build/backend/target/interviewvault-backend-*.jar app.jar
COPY content /app/content
ENV CONTENT_PATH=/app/content \
    JAVA_OPTS="-XX:MaxRAMPercentage=75"
USER app
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]

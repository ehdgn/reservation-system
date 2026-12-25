FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY . .
RUN chmod +x gradlew && ./gradlew bootJar --no-daemon

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/build/libs/*-SNAPSHOT.jar app.jar
ENV TZ=Asia/Seoul
# 앱이 뚫려도 컨테이너 안에서 관리자 권한을 얻지 못하게 한다. 앱은 /tmp 말고는 파일을 쓰지 않는다
RUN useradd --system app
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]

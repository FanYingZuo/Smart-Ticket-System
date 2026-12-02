FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /build
COPY pom.xml .
RUN mvn install -N -q
COPY notification-service/pom.xml notification-service/
RUN mvn -f notification-service/pom.xml dependency:go-offline -q || true
COPY notification-service/src notification-service/src
RUN mvn -f notification-service/pom.xml package -DskipTests -q

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl
WORKDIR /app
COPY --from=build /build/notification-service/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]

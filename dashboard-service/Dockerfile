FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /build
COPY pom.xml .
RUN mvn install -N -q
COPY dashboard-service/pom.xml dashboard-service/
RUN mvn -f dashboard-service/pom.xml dependency:go-offline -q || true
COPY dashboard-service/src dashboard-service/src
RUN mvn -f dashboard-service/pom.xml package -DskipTests -q

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl
WORKDIR /app
COPY --from=build /build/dashboard-service/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]

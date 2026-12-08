FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /build
COPY pom.xml .
RUN mvn install -N -q
COPY ai-assist-service/pom.xml ai-assist-service/
RUN mvn -f ai-assist-service/pom.xml dependency:go-offline -q || true
COPY ai-assist-service/src ai-assist-service/src
RUN mvn -f ai-assist-service/pom.xml package -DskipTests -q

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl
WORKDIR /app
COPY --from=build /build/ai-assist-service/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]

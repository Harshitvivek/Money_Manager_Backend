FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN addgroup --system money-manager && adduser --system --ingroup money-manager money-manager
COPY --from=build --chown=money-manager:money-manager /build/target/money-manager-backend-0.0.1-SNAPSHOT.jar app.jar
USER money-manager
EXPOSE 8080
ENV SERVER_PORT=8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

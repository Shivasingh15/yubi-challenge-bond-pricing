# Multi-stage deterministic build for Yubi High-Precision Bond Pricing Engine
FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
COPY tests ./tests
RUN mvn -B clean package

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

COPY --from=builder /app/target/bond-pricing-engine-1.0.0.jar /app/bond-pricing-engine.jar
EXPOSE 8080

ENTRYPOINT ["java", "-Xms256m", "-Xmx512m", "-jar", "/app/bond-pricing-engine.jar"]
CMD ["--mode=eval"]

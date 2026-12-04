# Multi-stage deterministic build for Yubi High-Precision Bond Pricing Engine
FROM maven:3.9.9-eclipse-temurin-21-alpine@sha256:5a8b906c4faa11d33f6c74758f67db8eac25441e14b0729f6d50ff78992be58a AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
COPY tests ./tests
RUN mvn -B clean package

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime
WORKDIR /app

COPY --from=builder /app/target/bond-pricing-engine-1.0.0.jar /app/bond-pricing-engine.jar
EXPOSE 8080

ENTRYPOINT ["java", "-Xms256m", "-Xmx512m", "-jar", "/app/bond-pricing-engine.jar"]
CMD ["--mode=eval"]

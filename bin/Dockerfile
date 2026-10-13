# ---------- Runtime image only ----------
FROM eclipse-temurin:17-jre-jammy AS builder

WORKDIR /app

# Copy the already-built Spring Boot fat jar
COPY target/*.jar app.jar

# Copy User Manual DOCX into the container
COPY files/UserManual.docx /app/files/UserManual.docx

# Azure App Service / Container Apps port
EXPOSE 8080

# JVM tuning for containers
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Djava.security.egd=file:/dev/./urandom"
ENV SPRING_PROFILES_ACTIVE=staging

# Run Spring Boot
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
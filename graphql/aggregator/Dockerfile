FROM eclipse-temurin:21-jre

COPY target/quarkus-app/ /deployments/

EXPOSE 8079
CMD ["java", "-jar", "/deployments/quarkus-run.jar"]

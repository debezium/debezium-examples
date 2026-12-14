FROM eclipse-temurin:21-jre

COPY target/debezium-vertx-demo-fat.jar /deployments/
USER 1001

CMD ["java", "-jar", "/deployments/debezium-vertx-demo-fat.jar"]

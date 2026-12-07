/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.example.endtoend.vertx;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vertx.config.ConfigRetriever;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.SocketAddress;
import io.vertx.kafka.client.consumer.KafkaConsumer;

public class Verticle extends AbstractVerticle {

    private static final String CONF_BOOTSTRAP_SERVERS = "bootstrap.servers";
    private static final String CONF_TOPIC = "demo.topic";
    private static final String CONF_PORT = "demo.port";

    private static final String DEFAULT_BOOTSTRAP_SERVERS = "kafka:9092";
    private static final String DEFAULT_TOPIC = "dbserver1_inventory_Hike_json";
    private static final int DEFAULT_PORT = 5000;

    private static final Logger LOG = LoggerFactory.getLogger(Verticle.class);

    @Override
    public void start(Promise<Void> startPromise) {
        final Map<SocketAddress, ServerWebSocket> sockets = new ConcurrentHashMap<>();
        final Buffer indexPage = vertx.fileSystem().readFileBlocking("html/index.html");

        ConfigRetriever.create(vertx).getConfig().compose(config -> {
            final int port = config.getInteger(resolveConfName(config, CONF_PORT), DEFAULT_PORT);

            return vertx.createHttpServer()
                    .requestHandler(request -> {
                        if ("/".equals(request.path())) {
                            request.response()
                                    .setChunked(true)
                                    .write(indexPage)
                                    .compose(v -> request.response().end());
                        }
                        else {
                            request.response().setStatusCode(400).end();
                        }
                    })
                    .webSocketHandshakeHandler(handshake -> {
                        if ("/changes".equals(handshake.path())) {
                            handshake.accept().onSuccess(socket -> {
                                LOG.info("New connection from {}", socket.remoteAddress());
                                sockets.put(socket.remoteAddress(), socket);
                                socket.closeHandler(closeHandler -> {
                                    LOG.info("Connection from {} closed", socket.remoteAddress());
                                    sockets.remove(socket.remoteAddress());
                                });
                            });
                        }
                        else {
                            handshake.reject();
                        }
                    })
                    .listen(port)
                    .compose(server -> {
                        final Map<String, String> kafkaConfig = new HashMap<>();
                        kafkaConfig.put(CONF_BOOTSTRAP_SERVERS,
                                config.getString(resolveConfName(config, CONF_BOOTSTRAP_SERVERS), DEFAULT_BOOTSTRAP_SERVERS));
                        kafkaConfig.put("key.deserializer", io.vertx.kafka.client.serialization.JsonObjectDeserializer.class.getName());
                        kafkaConfig.put("value.deserializer", io.vertx.kafka.client.serialization.JsonObjectDeserializer.class.getName());
                        kafkaConfig.put("group.id", "vertx-client");
                        kafkaConfig.put("auto.offset.reset", "earliest");
                        kafkaConfig.put("enable.auto.commit", "false");

                        // use consumer for interacting with Apache Kafka
                        final KafkaConsumer<JsonObject, JsonObject> consumer = KafkaConsumer.create(vertx, kafkaConfig);
                        consumer.handler(record -> {
                            final String message = message(record.value());
                            sockets.forEach((address, socket) -> {
                                LOG.debug("Writing message to a client {}", socket.remoteAddress());
                                socket.writeBinaryMessage(Buffer.buffer(message));
                            });
                            LOG.info(message);
                        });
                        return consumer.subscribe(config.getString(resolveConfName(config, CONF_TOPIC), DEFAULT_TOPIC));
                    });
        }).onSuccess(v -> {
            LOG.info("Vert.x WebSocket server is Ready");
            startPromise.complete();
        }).onFailure(t -> startPromise.fail(new IllegalStateException("Could not initialize application", t)));
    }

    private String resolveConfName(JsonObject config, String name) {
        final String envVar = name.toUpperCase().replace('.', '_');
        return config.containsKey(envVar) ? envVar : name;
    }

    private String message(JsonObject message) {
        final JsonObject payload = message != null ? message.getJsonObject("payload") : null;
        if (payload == null) {
            return "Change: null";
        }
        return String.format("Change: before = %s, after = %s",
                payload.getJsonObject("before"),
                payload.getJsonObject("after"));
    }

    public static void main(String[] args) {
        Vertx vertx = Vertx.vertx();
        vertx.deployVerticle(new Verticle());
    }
}

/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.examples.graphql;

import java.util.concurrent.atomic.AtomicReference;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.debezium.examples.graphql.model.Order;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.operators.multi.processors.BroadcastProcessor;

/**
 * Consumes the Debezium change events of the {@code orders} table and publishes the new orders to
 * all GraphQL subscribers.
 */
@ApplicationScoped
public class OrderPublisher {

    private static final Logger LOG = Logger.getLogger(OrderPublisher.class);

    @Inject
    ObjectMapper mapper;

    private final BroadcastProcessor<Order> processor = BroadcastProcessor.create();
    private final AtomicReference<Order> latest = new AtomicReference<>();

    @Incoming("orders")
    public void receive(String event) {
        final Order order = toOrder(event);
        if (order != null) {
            latest.set(order);
            processor.onNext(order);
        }
    }

    public Multi<Order> getPublisher() {
        return processor.onOverflow().buffer();
    }

    public Order getLatest() {
        return latest.get();
    }

    /**
     * Extracts the new state of the order from a change event, with or without the Kafka Connect schema envelope.
     */
    private Order toOrder(String event) {
        if (event == null) {
            // tombstone
            return null;
        }
        try {
            JsonNode node = mapper.readTree(event);
            if (node.has("payload")) {
                node = node.get("payload");
            }
            final JsonNode after = node.get("after");
            if (after == null || after.isNull()) {
                // delete event
                return null;
            }
            return new Order(
                    after.get("id").asText(),
                    after.get("ts").asText(),
                    after.get("customer_id").asLong(),
                    after.get("product_id").asLong(),
                    after.get("quantity").asInt());
        }
        catch (Exception e) {
            LOG.error("Could not process change event", e);
            LOG.tracef("Offending change event: %s", event);
            return null;
        }
    }
}

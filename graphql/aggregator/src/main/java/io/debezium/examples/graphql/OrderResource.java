/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.examples.graphql;

import jakarta.inject.Inject;

import org.eclipse.microprofile.graphql.Description;
import org.eclipse.microprofile.graphql.GraphQLApi;
import org.eclipse.microprofile.graphql.Name;
import org.eclipse.microprofile.graphql.NonNull;
import org.eclipse.microprofile.graphql.Query;
import org.jboss.logging.Logger;

import io.debezium.examples.graphql.model.Order;
import io.smallrye.graphql.api.Subscription;
import io.smallrye.mutiny.Multi;

@GraphQLApi
public class OrderResource {

    private static final Logger LOG = Logger.getLogger(OrderResource.class);

    @Inject
    OrderPublisher publisher;

    @Query
    @NonNull
    @Description("Say Hello to our API (health check)")
    public String hello() {
        return "GraphQL API is alive";
    }

    @Query
    @Description("Return the latest order")
    public Order latestOrder() {
        return publisher.getLatest();
    }

    @Subscription
    @Description("Gets invoked for each new placed order")
    @NonNull
    public Multi<Order> onNewOrder(@Name("withMinQuantity") Integer withMinQuantity, @Name("withProductId") Integer withProductId) {
        LOG.infof("New subscription for orders%s%s",
                withMinQuantity != null ? " with at least " + withMinQuantity + " quantity" : "",
                withProductId != null ? " with product id " + withProductId : "");

        Multi<Order> orders = publisher.getPublisher();
        if (withMinQuantity != null) {
            orders = orders.select().where(o -> o.getQuantity() >= withMinQuantity);
        }
        if (withProductId != null) {
            orders = orders.select().where(o -> o.getProductId() == withProductId);
        }
        return orders;
    }
}

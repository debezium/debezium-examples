/*
 * Copyright Debezium Authors.
 *
 * Licensed under the Apache Software License version 2.0, available at http://www.apache.org/licenses/LICENSE-2.0
 */
package io.debezium.examples.graphql.model;

import org.eclipse.microprofile.graphql.Description;
import org.eclipse.microprofile.graphql.Id;
import org.eclipse.microprofile.graphql.NonNull;

@Description("Represents an Order in our shop")
public class Order {

    private final String id;
    private final String timestamp;
    private final long customerId;
    private final long productId;
    private final int quantity;

    public Order(String id, String timestamp, long customerId, long productId, int quantity) {
        this.id = id;
        this.timestamp = timestamp;
        this.customerId = customerId;
        this.productId = productId;
        this.quantity = quantity;
    }

    @NonNull
    @Description("Unique identifier (immutable) of this Order")
    public String getId() {
        return id;
    }

    @NonNull
    @Description("Time when this order has been processed")
    public String getTimestamp() {
        return timestamp;
    }

    @Id
    @Description("ID of the customer that has placed this order")
    public long getCustomerId() {
        return customerId;
    }

    @Id
    @Description("ID of the product thas has been purchased with this order")
    public long getProductId() {
        return productId;
    }

    @Description("Number of products bought")
    public int getQuantity() {
        return quantity;
    }

    @Override
    public String toString() {
        return "Order [id=" + id + ", timestamp=" + timestamp + ", productId=" + productId + ", customerId=" + customerId + ", quantity=" + quantity + "]";
    }
}

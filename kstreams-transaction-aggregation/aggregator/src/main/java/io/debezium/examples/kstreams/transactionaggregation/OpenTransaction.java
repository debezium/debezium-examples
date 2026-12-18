package io.debezium.examples.kstreams.transactionaggregation;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/**
 * Holds the state of an open transaction. Events are indexed by their total_order.
 * expectedEventCount and dataCollections remain null until the END event arrives.
 * firstSeen records the transaction's first-seen time in the timeout clock's units.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpenTransaction(Map<Long, AggregatedEvent> events,
                              Long expectedEventCount,
                              List<DataCollectionItem> dataCollections,
                              long tsMs,
                              long firstSeen) {
}

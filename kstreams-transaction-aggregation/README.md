# Kafka Streams Transaction Aggregation

This example shows how to rebuild whole database transactions from Debezium change events with Kafka Streams.

A transaction that touches several tables produces one change event per row, each on the topic of its table.
With transaction metadata enabled, the Debezium Postgres connector also publishes a BEGIN and an END event per transaction on a separate topic, and stamps every change event with the transaction it belongs to.
The _aggregator_ application uses that metadata to collect the events of each transaction and publish it as a single message, in commit order of its events, on the `aggregated-transactions` topic.

The aggregator is a [Quarkus](https://quarkus.io) application using the Kafka Streams extension.

## How it works

The connector is registered with `provide.transaction.metadata` set to `true`.
For each transaction it publishes:

* a BEGIN and an END event on `dbserver1.transaction`; END carries the number of events in the transaction (`event_count`), also per table (`data_collections`);
* the change events on the table topics (`dbserver1.inventory.customers`, `dbserver1.inventory.orders`, ...), each with a `transaction` block holding the transaction id and the event's position in the transaction (`total_order`).

The aggregator reads all these topics through one subscription by pattern, `dbserver1\.(transaction|inventory\..*)`, so a table that is captured later is picked up without a code change.
Its topology:

1. drops tombstones and snapshot events (snapshot events carry no transaction block);
2. re-keys every message by the transaction id, the part of the Postgres id `txId:LSN` before the colon, and repartitions by it, so that all messages of a transaction reach the same stream task;
3. collects the events of each open transaction in a state store, keyed by `total_order`, so duplicates count once and order is restored;
4. emits the transaction as `COMPLETE` as soon as END has arrived and the number of distinct events equals END's `event_count`.

END is not completeness: the events of a transaction come from different topics and partitions, so END can arrive before some of them, and data events can arrive before BEGIN.
The aggregator does not need BEGIN at all.

A transaction that never completes, because an event or END never arrives, is emitted as `INCOMPLETE` once it has been open longer than a timeout.
Empty transactions (END with `event_count` 0, for example a transaction that only changed tables outside the capture) produce no output.

## Output

Each message on `aggregated-transactions` is keyed by the transaction id (`795` for the transaction in "Running the example") and has the transaction's commit time as its record timestamp.
The value lists the events in `total_order`, each reduced to the table, the operation and the row before and after; the topic holds each value on one line, formatted here:

```json
{
  "status": "COMPLETE",
  "ts_ms": 1797274180061,
  "expected_event_count": 3,
  "received_event_count": 3,
  "data_collections": [
    {"data_collection": "inventory.customers", "event_count": 1},
    {"data_collection": "inventory.orders", "event_count": 2}
  ],
  "events": [
    {
      "table": "inventory.customers",
      "op": "u",
      "before": {"id": 1001, "first_name": "Sally", "last_name": "Thomas", "email": "sally.thomas@acme.com"},
      "after": {"id": 1001, "first_name": "Sally", "last_name": "Thomas", "email": "sally.novo@example.com"}
    },
    {
      "table": "inventory.orders",
      "op": "c",
      "before": null,
      "after": {"id": 10005, "order_date": 20801, "purchaser": 1001, "quantity": 2, "product_id": 102}
    },
    {
      "table": "inventory.orders",
      "op": "c",
      "before": null,
      "after": {"id": 10006, "order_date": 20801, "purchaser": 1001, "quantity": 1, "product_id": 105}
    }
  ]
}
```

`ts_ms` and `order_date` depend on when the example runs: `order_date` is a Postgres `DATE`, which Debezium sends as the number of days since 1970-01-01 (20801 is 2026-12-14).

An `INCOMPLETE` transaction has the events received so far.
If its END never arrived, `expected_event_count` and `data_collections` are `null`, and `ts_ms` comes from the events' `source.ts_ms`.
A consumer can see which tables miss events by comparing the `table` of the events with `data_collections`.

`before` holds the whole previous row in this example because the `customers` and `orders` tables of the example database have `REPLICA IDENTITY FULL`; with the Postgres default it only holds the key.

## Running the example

Unless stated otherwise, run the commands in this section from this example's directory, `kstreams-transaction-aggregation`; `../.env` is the `.env` file at the root of the repository, shared by all examples.

Build the aggregator first: its Docker image copies the Quarkus build output (`target/quarkus-app/`).

```shell
mvn clean package -f aggregator/pom.xml
```

Start Kafka, Kafka Connect, Postgres and the aggregator:

```shell
docker compose --env-file ../.env up --build
```

In another terminal, from the same directory, register the connector:

```shell
curl -i -X PUT -H "Content-Type: application/json" \
    http://localhost:8083/connectors/inventory-connector/config \
    -d @register-postgres.json
```

The response starts with `HTTP/1.1 201 Created`, or `200 OK` if the connector already exists, since `PUT` creates or updates it; if Kafka Connect is still starting, `curl` cannot connect: wait a few seconds and run it again.
The full response, with the connector's configuration as JSON after the headers:

```text
HTTP/1.1 201 Created
Server: Jetty(12.0.34)
Date: Mon, 14 Dec 2026 18:26:44 GMT
Location: http://localhost:8083/connectors/inventory-connector
Content-Type: application/json
Content-Length: 512

{"name":"inventory-connector","config":{"connector.class":"io.debezium.connector.postgresql.PostgresConnector","tasks.max":"1","database.hostname":"postgres","database.port":"5432","database.user":"postgres","database.password":"postgres","database.dbname":"postgres","topic.prefix":"dbserver1","schema.include.list":"inventory","provide.transaction.metadata":"true","topic.creation.default.partitions":"3","topic.creation.default.replication.factor":"1","name":"inventory-connector"},"tasks":[],"type":"source"}
```

The connector first takes a snapshot of the existing rows.
Snapshot events belong to no transaction and are not aggregated, and neither are transactions committed before the connector was registered: their rows arrive through the snapshot.
Wait until the aggregator is running: the first terminal shows an `aggregator-1` line with `State transition from REBALANCING to RUNNING`, which this command finds:

```shell
docker compose --env-file ../.env logs aggregator | grep "REBALANCING to RUNNING"
```

```text
aggregator-1  | 2026-12-14 18:26:54,469 INFO  [org.apache.kafka.streams.KafkaStreams] (kstreams-transaction-aggregator-0efcdcdf-842b-460b-b2cd-23af26ac93a6-StreamThread-1) stream-client [kstreams-transaction-aggregator-0efcdcdf-842b-460b-b2cd-23af26ac93a6] State transition from REBALANCING to RUNNING
```

Then run a transaction that updates a customer and inserts two orders for it:

```shell
docker compose --env-file ../.env exec postgres psql -U postgres -c "BEGIN; \
    UPDATE inventory.customers SET email = 'sally.novo@example.com' WHERE id = 1001; \
    INSERT INTO inventory.orders (order_date, purchaser, quantity, product_id) VALUES (CURRENT_DATE, 1001, 2, 102); \
    INSERT INTO inventory.orders (order_date, purchaser, quantity, product_id) VALUES (CURRENT_DATE, 1001, 1, 105); \
    COMMIT;"
```

```text
BEGIN
UPDATE 1
INSERT 0 1
INSERT 0 1
COMMIT
```

Read the aggregated transactions, with their keys:

```shell
docker compose --env-file ../.env exec kafka /kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server kafka:9092 \
    --topic aggregated-transactions \
    --from-beginning \
    --formatter-property print.key=true \
    --isolation-level read_committed
```

Besides a notice about the consumer rebalance protocol, the consumer prints one line per transaction: the key, a tab and the value.
It keeps waiting for new transactions; stop it with Ctrl+C.

```text
795	{"status":"COMPLETE","ts_ms":1797274180061,"expected_event_count":3,"received_event_count":3,"data_collections":[{"data_collection":"inventory.customers","event_count":1},{"data_collection":"inventory.orders","event_count":2}],"events":[{"table":"inventory.customers","op":"u","before":{"id":1001,"first_name":"Sally","last_name":"Thomas","email":"sally.thomas@acme.com"},"after":{"id":1001,"first_name":"Sally","last_name":"Thomas","email":"sally.novo@example.com"}},{"table":"inventory.orders","op":"c","before":null,"after":{"id":10005,"order_date":20801,"purchaser":1001,"quantity":2,"product_id":102}},{"table":"inventory.orders","op":"c","before":null,"after":{"id":10006,"order_date":20801,"purchaser":1001,"quantity":1,"product_id":105}}]}
^CProcessed a total of 1 messages
```

The aggregator runs with `exactly_once_v2`, so its output is written in Kafka transactions; consumers should read with `isolation.level=read_committed`, which leaves out output that was aborted.

Shut the example down:

```shell
docker compose --env-file ../.env down
```

The example's end-to-end test, `test.yaml`, runs these steps and checks the COMPLETE message; run it from the repository root, one level up:

```shell
cd ..
python3 scripts/run-example-test.py kstreams-transaction-aggregation
```

It prints each step as it runs and ends with `[PASS] All steps completed successfully.`; it removes the stack when it finishes.

The unit tests (`mvn clean verify -f aggregator/pom.xml`, class `TransactionAggregatorTopologyTest`) use `TopologyTestDriver` with change events captured from this setup and cover the cases a running stack cannot produce on demand:

| Situation | What the aggregator does |
| --- | --- |
| Every event and END arrive, in any order: END before the last event, an event before BEGIN, events out of `total_order` | Emits the transaction as `COMPLETE`, with its events in `total_order` |
| A data event arrives twice | Counts it once |
| Transactions interleave, or an older one still waits for an event | Keeps each one apart and emits each as soon as it completes |
| Snapshot events, tombstones, transactions with no captured change | Skips them, with no output |
| A data event or END never arrives, or only END arrives | Emits the transaction as `INCOMPLETE` after the timeout |
| The aggregator was down longer than the timeout | Keeps its open transactions, which complete once their events arrive |
| An event, or a late BEGIN, of a transaction already emitted | Drops it while the transaction's "already emitted" marker is kept (see the design notes) |
| The marker retention is not greater than the timeout | Refuses to start |

## Configuration

`aggregator/src/main/resources/application.properties`:

| Property | Value | Meaning |
| --- | --- | --- |
| `transactions.input-pattern` | `dbserver1\\.(transaction\|inventory\\..*)` | The topics to read: the transaction topic and every captured table |
| `transactions.output-topic` | `aggregated-transactions` | Where the aggregated transactions go |
| `transactions.timeout` | `5M` | How long a transaction can stay open before it is emitted as `INCOMPLETE`, measured on the aggregator's own clock (see below) |
| `transactions.punctuation-interval` | `1S` | How often open transactions are checked against the timeout |
| `transactions.marker-retention` | `10M` | How long, in commit time, emitted transactions are remembered (see below); must be greater than the timeout, or the aggregator refuses to start |

Durations are a number and a unit (`5M`, `1S`; `S`, `M`, `H`, `D` or `ms`) or ISO-8601 (`PT5M`).
Each `transactions.*` property can be overridden with an environment variable on the `aggregator` service of `docker-compose.yaml`, named after the property in upper case with `.` and `-` as `_`; for example, `TRANSACTIONS_MARKER_RETENTION=30M`.

Kafka Streams settings in the same file:

| Property | Value | Meaning |
| --- | --- | --- |
| `quarkus.kafka-streams.application-id` | `kstreams-transaction-aggregator` | The consumer group, and the prefix of the aggregator's internal topics (repartition and changelogs) |
| `quarkus.kafka-streams.bootstrap-servers` | `localhost:9092` | The broker for a run outside Docker; the compose file sets `kafka:9092` |
| `kafka-streams.processing.guarantee` | `exactly_once_v2` | Output, state and input offsets are committed together; consumers read with `read_committed` |
| `kafka-streams.commit.interval.ms` | `1000` | How often that commit happens: the output reaches `read_committed` consumers within about a second |
| `kafka-streams.metadata.max.age.ms` | `500` | A newly captured table's topic joins the subscription within half a second; with the default (5 minutes), a transaction that touches a new table in that window could time out as `INCOMPLETE` |

## Design notes and limits

**The connector's capture defines a transaction.**
END counts the events of every captured table, so the aggregator reads every captured table's topic.
Changes to tables outside the capture are not part of the aggregated transaction.

**Partitions.**
The connector creates its topics with three partitions (`topic.creation.default.partitions`), so the events of one transaction land in different partitions, as in production.
With one partition, every event would reach the same task and an aggregator without the re-key would look correct.
Three partitions show why the re-key is needed; it is not a sizing recommendation.

**The timeout runs on the aggregator's own clock.**
The age of an open transaction is counted from the moment the aggregator first sees it, in punctuations: each one adds one interval to a clock kept in a state store, and Kafka Streams fires a single punctuation after a pause of any length.
A transaction is emitted once its age is greater than the timeout, so at most one punctuation interval after it and never before; the timeout counts the time the aggregator was running, not calendar time.
So an aggregator that was down does not expire the transactions it had open, and their remaining events, waiting in the input topics, still complete them.
The clock keeps running while the connector is down, though: a transaction left half-published by a stopped connector is emitted as `INCOMPLETE` after the timeout.
The same happens when the aggregator needs longer than the timeout to work through a backlog.

**Late and replayed events are dropped.**
After a connector restart, Kafka Connect publishes again what came after its last committed offset (up to 60 s of events by default).
To publish each transaction once, the aggregator keeps an "already emitted" marker per transaction, in a window store written with the transaction's commit time; later events of a marked transaction are dropped and logged.
A marker is forgotten once the aggregator has emitted a transaction committed more than `transactions.marker-retention` later.
Replayed events arrive before that, since the connector replays before publishing anything newer; while the connector is down, nothing newer arrives and the markers stay.
The retention must be greater than the timeout: a transaction emitted as `INCOMPLETE` leaves about one timeout after it was first seen, when newer transactions may already have moved the store's commit time ahead, and with a shorter retention its marker would be forgotten as soon as it is written.
An event of a transaction that was emitted as `INCOMPLETE` is dropped too, and logged: that is data the timeout gave up on.
A possible extension is to emit a correction instead, re-publishing the transaction with the same key for a compacted topic, at the cost of consumers handling versions.

**State stores.**
The aggregator uses three persistent stores: the open transactions and the timeout clock in key-value stores, the markers in a window store, which forgets them by commit time with no code for it.
The example mounts no volume for Kafka Streams' state directory, so a recreated container rebuilds its stores from their changelog topics.
A restarted aggregator can wait up to the consumer session timeout (45 s by default) before its tasks are assigned again.

**Output order.**
Transactions are published when they close in the aggregator, not in commit order.
A consumer that needs commit order can sort by `ts_ms`.

**Message size.**
A large transaction becomes a large message, which can exceed the producer's `max.request.size` and the broker's `message.max.bytes` (1 MiB by default).

**Postgres only.**
The transaction id is the part of the Postgres `txId:LSN` id before the colon; other connectors build the id differently.
The connector uses the default `decoderbufs` plug-in; `pgoutput` works the same for this example, except that it skips transactions with no change in its publication (a DDL-only transaction, for example), which then produce no BEGIN and END.
The connector's replication slot holds WAL on the Postgres server until the connector confirms it; for captured tables that rarely change, see `heartbeat.interval.ms` in the connector documentation.

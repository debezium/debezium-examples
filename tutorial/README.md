# Debezium Tutorial

This demo automatically deploys the topology of services as defined in the [Debezium Tutorial](https://debezium.io/documentation/reference/stable/tutorial.html).

- [Debezium Tutorial](#debezium-tutorial)
  * [Using MySQL](#using-mysql)
    + [Using MySQL and the Avro message format](#using-mysql-and-the-avro-message-format)
      - [Kafka Connect Worker configuration](#kafka-connect-worker-configuration)
      - [Debezium Connector configuration](#debezium-connector-configuration)
  * [Using Postgres](#using-postgres)
  * [Using MongoDB](#using-mongodb)
  * [Using Oracle](#using-oracle)
  * [Using SQL Server](#using-sql-server)
  * [Using Db2](#using-db2)
  * [Using Db2 for iSeries](#using-db2-for-iseries)
  * [Using Cassandra](#using-cassandra)
  * [Using Vitess](#using-vitess)
  * [Using TimescaleDB](#using-timescaledb)
  * [Using Informix](#using-informix)
  * [Using MariaDB](#using-mariadb)
  * [Using SQLite](#using-sqlite)
  * [Using externalized secrets](#using-externalized-secrets)
  * [Running without ZooKeeper](#running-without-zookeeper)
  * [Debugging](#debugging)
  * [Message output variants](#message-output-variants)

## Using MySQL

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-mysql.yaml up

# Start MySQL connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-mysql.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq .payload"

# Modify records in the database via MySQL client
docker-compose -f docker-compose-mysql.yaml exec mysql bash -c 'mysql -u $MYSQL_USER -p$MYSQL_PASSWORD inventory'

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-mysql.yaml down
```

The consumer prints only the `payload` part of each message.
See [Message output variants](#message-output-variants) to also print the message schema, the message key, or just the `op`, `before` and `after` fields.

### Using MySQL and the Avro message format

To use [Avro-style messages](https://debezium.io/documentation/reference/stable/configuration/avro.html) instead of JSON,
Avro can be configured one of two ways,
in the Kafka Connect worker configuration or in the connector configuration.
Using Avro in conjunction with the schema registry allows for much more compact messages.

#### Kafka Connect Worker configuration

Configuring Avro at the Kafka Connect worker involves using the same steps above for MySQL but instead using the _docker-compose-mysql-avro-worker.yaml_ configuration file instead.
The Compose file configures the Connect service to use the Avro (de-)serializers for the Connect instance and starts one more additional service, the Confluent schema registry.

#### Debezium Connector configuration

Configuring Avro at the Debezium Connector involves specifying the converter and schema registry as a part of the connectors configuration.
To do this, follow the same steps above for MySQL but instead using the _docker-compose-mysql-avro-connector.yaml_ and _register-mysql-avro.json_ configuration files.
The Compose file configures the Connect service to use the default (de-)serializers for the Connect instance and starts one additional service, the Confluent schema registry.
The connector configuration file configures the connector but explicitly sets the (de-)serializers for the connector to use Avro and specifies the location of the schema registry.

You can access the first version of the schema for `customers` values like so:

```shell
curl -X GET http://localhost:8081/subjects/dbserver1.inventory.customers-value/versions/1
```

Or, if you have the `jq` utility installed, you can get a formatted output like this:

```shell
curl -X GET http://localhost:8081/subjects/dbserver1.inventory.customers-value/versions/1 | jq '.schema | fromjson'
```

If you alter the structure of the `customers` table in the database and trigger another change event,
a new version of that schema will be available in the registry.

The service registry also comes with a console consumer that can read the Avro messages:

```shell
docker-compose -f docker-compose-mysql-avro-worker.yaml exec schema-registry /usr/bin/kafka-avro-console-consumer \
    --bootstrap-server kafka:9092 \
    --from-beginning \
    --property print.key=true \
    --property schema.registry.url=http://schema-registry:8081 \
    --topic dbserver1.inventory.customers
```

### Using MySQL and Apicurio Registry

The Apicurio Registry integration has been moved to its own dedicated top-level example.
See the [apicurio](../apicurio/README.md) example for full details on all supported converter modes.

## Using Postgres

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-postgres.yaml up

# Start Postgres connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-postgres.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq .payload"

# Modify records in the database via Postgres client
docker-compose -f docker-compose-postgres.yaml exec postgres env PGOPTIONS="--search_path=inventory" bash -c 'psql -U $POSTGRES_USER postgres'

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-postgres.yaml down
```

## Using MongoDB

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-mongodb.yaml up

# Start MongoDB connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-mongodb.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq .payload"

# Modify records in the database via MongoDB client
docker-compose -f docker-compose-mongodb.yaml exec mongodb bash -c 'mongosh -u $MONGODB_USER -p $MONGODB_PASSWORD --authenticationDatabase admin inventory'

db.customers.insert([
    { _id : NumberLong("1005"), first_name : 'Bob', last_name : 'Hopper', email : 'thebob@example.com', unique_id : UUID() }
]);

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-mongodb.yaml down
```

## Using Oracle

This assumes Oracle is running on localhost
(or is reachable there, e.g. by means of running it within a VM or Docker container with appropriate port configurations)
and set up with the configuration, users and grants described in the Debezium [Vagrant set-up](https://github.com/debezium/oracle-vagrant-box).

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-oracle.yaml up --build

# Insert test data
cat debezium-with-oracle-jdbc/init/inventory.sql | docker exec -i dbz_oracle sqlplus debezium/dbz@//localhost:1521/ORCLPDB1
```

The Oracle connector can be used to interact with Oracle either using the Oracle LogMiner API or the Oracle XStreams API.

### LogMiner

The connector by default will use Oracle LogMiner.
Adjust the host name of the database server in the `register-oracle-logminer.json` as per your environment.
Then register the Debezium Oracle connector:

```shell
# Start Oracle connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-oracle-logminer.json

# Create a test change record
echo "INSERT INTO customers VALUES (NULL, 'John', 'Doe', 'john.doe@example.com');" | docker exec -i dbz_oracle sqlplus debezium/dbz@//localhost:1521/ORCLPDB1

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t server1.DEBEZIUM.CUSTOMERS | jq .payload"

# Modify other records in the database via Oracle client
docker exec -i dbz_oracle sqlplus debezium/dbz@//localhost:1521/ORCLPDB1

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-oracle.yaml down
```

## Using SQL Server

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-sqlserver.yaml up

# Initialize database and insert test data
cat debezium-sqlserver-init/inventory.sql | docker-compose -f docker-compose-sqlserver.yaml exec -T sqlserver bash -c '/opt/mssql-tools18/bin/sqlcmd -U sa -P $SA_PASSWORD -C -N o'

# Start SQL Server connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-sqlserver.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t server1.testDB.dbo.customers | jq .payload"

# Modify records in the database via SQL Server client (do not forget to add `GO` command to execute the statement)
docker-compose -f docker-compose-sqlserver.yaml exec sqlserver bash -c '/opt/mssql-tools18/bin/sqlcmd -U sa -P $SA_PASSWORD -C -N o -d testDB'

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-sqlserver.yaml down
```

## Using Db2

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-db2.yaml up --build

# Start Db2 connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-db2.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t db2server.DB2INST1.CUSTOMERS | jq .payload"

# Modify records in the database via Db2 client
docker-compose -f docker-compose-db2.yaml exec db2server bash -c 'su - db2inst1'
db2 connect to TESTDB
db2 "INSERT INTO DB2INST1.CUSTOMERS(first_name, last_name, email) VALUES ('John', 'Doe', 'john.doe@example.com');"
# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-db2.yaml down
```

## Using Db2 for iSeries

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
export DEBEZIUM_VERSION=2.6

docker-compose -f docker-compose-ibmi.yaml up --build

# Initialize datafiles and insert some test data
docker-compose -f docker-compose-ibmi.yaml exec connect bash -c 'groovy/bin/groovy initdb.groovy <HOSTNAME> <DATA_LIBRARY> <USERNAME> <PASSWORD>'

# Log into the database console and enable journal for the test data
# These and the following commands expects that the captured data are stored in DBZDATA library
STRJRNPF FILE(DBZDATA/PRODUCTS) JRN(DBZJOURNAL/DBZJRN1) OMTJRNE(*OPNCLO) IMAGES(*BOTH)
STRJRNPF FILE(DBZDATA/PRODUCTS_ON_HAND) JRN(DBZJOURNAL/DBZJRN1) OMTJRNE(*OPNCLO) IMAGES(*BOTH)
STRJRNPF FILE(DBZDATA/ORDERS) JRN(DBZJOURNAL/DBZJRN1) OMTJRNE(*OPNCLO) IMAGES(*BOTH)
STRJRNPF FILE(DBZDATA/CUSTOMERS) JRN(DBZJOURNAL/DBZJRN1) OMTJRNE(*OPNCLO) IMAGES(*BOTH)

# Start Db2 connector, it is necessary to replace placholders in register-ibmi.json file with real values
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-ibmi.json

# Consume messages from a Debezium topic
docker-compose -f docker-compose-ibmi.yaml exec kafka /kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server kafka:9092 \
    --from-beginning \
    --property print.key=true \
    --topic dbserver1.DBZDATA.CUSTOMERS

# Modify records in the database via the script
docker-compose -f docker-compose-ibmi.yaml exec connect bash -c "groovy/bin/groovy initdb.groovy <HOSTNAME> <DATA_LIBRARY> <USERNAME> <PASSWORD> \"INSERT INTO DBZDATA.CUSTOMERS(first_name, last_name, email) VALUES ('John', 'Doe', 'john.doe@example.com')\""

# Shut down the cluster
docker-compose -f docker-compose-ibmi.yaml down
```

## Using Cassandra

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-cassandra.yaml up --build

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t test_prefix.testdb.customers | jq .payload"

# Modify records in the database via Cassandra client (note the TX logs will only be flushed out,
and thus be picked up by the connector, after accumulating 1 MB of changes)

docker-compose -f docker-compose-cassandra.yaml exec cassandra bash -c 'cqlsh --keyspace=testdb'

INSERT INTO customers(id,first_name,last_name,email) VALUES (5,'Roger','Poor','roger@poor.com');
UPDATE customers set first_name = 'Barry' where id = 5;
DELETE FROM customers WHERE id = 5;

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-cassandra.yaml down
```

## Using Vitess

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-vitess.yaml up --build

# Start Vitess connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-vitess.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.products | jq .payload"

# Modify records in the database via MySQL client
docker-compose -f docker-compose-vitess.yaml exec vitess bash -c 'mysql -h 127.0.0.1 -P 15306 inventory'

INSERT INTO products (name, description, weight) VALUES ('Debezium in Action', 'Book', 10);
UPDATE products SET description = 'Video' WHERE id = 1000;
DELETE FROM products WHERE id = 1000;

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-vitess.yaml down
```

In this example, the Vitess setup has 2 keyspaces (a.k.a. schemas in MySQL's term):

- 1 unsharded keyspace: `customer`, which contains 1 table `customer`, and some technical Sequence tables used by Vitess itself.
- 1 sharded keyspace: `inventory`, which contains 3 tables `products`, `products_on_hand` and `orders`. This sharded keyspace has 2 shards (`-80` and `80-`), the sharding key is the product id column of each of the 3 tables, this is, the `id` column in the `products` table, the `product_id` column in the `products_on_hand` table, the `product_id` column in the `orders` table.

The unsharded keyspace `customer` has only 1 shard, the sharded keyspace `inventory` has 2 shards. Each shard consists of their own MySQL cluster that has 3 MySQL processes: 1 master and 2 replicas. Vitess uses 1 instance of `vttablet` as the sidecar for each MySQL process.

There are 3 other Vitess processes running in the same container: `vtgate`, `vtctld` and `etcd`. Typically, MySQL clients (e.g. JDBC) send queries to `vtgate`, who routes queries to `vttablets`, who in turn run the query in their local MySQL instance. `vtctld` is a long-running process for admin operations such as adding new keyspaces. Keyspaces' metadata (a.k.a topology) is stored in `etcd`. `vtgate` is stateless and reads the topology from `etcd` and cache it locally.

In summary, the following diagram shows the Vitess container's sharding setup and all the processes running inside the Vitess container:

![Vitess Sharding Setup](vitess-sharding-setup.png)

If you want to experiment with taking down individual vitess component (e.g. `vtgate`), or taking down any MySQL process, or even a single shard, you need to get a shell within the Vitess container and kill the corresponding process(es). For example:
```shell
# Get a shell within the Vitess container
docker exec -it tutorial_vitess_1 bash

# List all the processes in the Vitess container
ps -ef

# Find and kill the vtgate process
ps -ef | grep vtgate
kill -9 <vtgate_process_id>

# Find and kill all the processes of the -80 shard
for pid in $(ps -ef | awk '/00000002/ {print $2}'); do kill -9 $pid; done
```

## Using TimescaleDB

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-timescaledb.yaml up --build

# Start Postgres connector TimescaleDB transformation
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-timescaledb.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t timescaledb.public.conditions | jq .payload"

# Modify records in the database via Postgres client
docker-compose -f docker-compose-timescaledb.yaml exec timescaledb env PGOPTIONS="--search_path=public" bash -c 'psql -U $POSTGRES_USER postgres'

INSERT INTO conditions VALUES (now(), 'Prague', 30, 50);

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-timescaledb.yaml down
```

## Using Informix

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-ifx.yaml up --build

# Start Informix connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-ifx.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t ifxserver.informix.customers | jq .payload"

# Modify records in the database via dbaccess client
docker-compose -f docker-compose-ifx.yaml exec ifxserver bash -cl 'dbaccess sysuser -'

INSERT INTO informix.customers(first_name, last_name, email) VALUES ('John', 'Doe', 'john.doe@example.com');

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-ifx.yaml down
```

## Using MariaDB

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-mariadb.yaml up

# Start MariaDB connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-mariadb.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq .payload"

# Modify records in the database via MariaDB client
docker compose -f docker-compose-mariadb.yaml exec mariadb bash -c 'mariadb -u $MARIADB_USER -p$MARIADB_PASSWORD inventory'

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-mariadb.yaml down
```

## Using SQLite

SQLite has no server, so the connector opens the database file directly and must run on the same host as the application that writes to it.
In this setup the database file is `/data/inventory.db` inside the Kafka Connect container, and the `sqlite3` client runs there too.
The connector is not part of the Debezium Connect image, so the compose file builds an image that downloads its plugin from Maven Central.

```shell
# Build the Connect image with the SQLite connector and start the topology
docker-compose --env-file ../.env -f docker-compose-sqlite.yaml up --build

# Create the database and insert test data
cat debezium-sqlite-init/inventory.sql | docker-compose -f docker-compose-sqlite.yaml exec -T connect sqlite3 /data/inventory.db

# Start SQLite connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-sqlite.json

# Consume messages from a Debezium topic (prints only the payload of each message, see "Message output variants" below)
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.customers | jq .payload"

# Modify records in the database via SQLite client
docker-compose -f docker-compose-sqlite.yaml exec connect sqlite3 /data/inventory.db

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-sqlite.yaml down
```

## Using externalized secrets

Kafka Connect allows [externalization](https://cwiki.apache.org/confluence/display/KAFKA/KIP-297%3A+Externalizing+Secrets+for+Connect+Configurations) of secrets into a separate configuration repository.
The configuration is done at both worker and connector level.

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-mysql-ext-secrets.yaml up

# Start MySQL connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-mysql-ext-secrets.json

# Check plugin configuration to see that secrets are not visible
curl -s http://localhost:8083/connectors/inventory-connector/config | jq .

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-mysql-ext-secrets.yml down
```

## Running without ZooKeeper

Since Apache Kafka 2.8 and Debezium 1.7, there is **experimental** support for running Kafka without ZooKeeper ("KRaft" mode).

```shell
# Start the topology as defined in https://debezium.io/documentation/reference/stable/tutorial.html
docker-compose --env-file ../.env -f docker-compose-zookeeperless-kafka-combined.yaml up

# Start Postgres connector
curl -i -X POST -H "Accept:application/json" -H  "Content-Type:application/json" http://localhost:8083/connectors/ -d @register-postgres.json

# Consume messages from a Debezium topic
docker-compose -f docker-compose-zookeeperless-kafka-combined.yaml exec kafka-1 /kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server kafka-1:9092 \
    --from-beginning \
    --property print.key=true \
    --topic dbserver1.inventory.customers

# Modify records in the database via Postgres client
docker-compose -f docker-compose-zookeeperless-kafka-combined.yaml exec postgres env PGOPTIONS="--search_path=inventory" bash -c 'psql -U $POSTGRES_USER postgres'

# Shut down the cluster
docker-compose --env-file ../.env -f docker-compose-zookeeperless-kafka-combined.yaml down
```

Running in KRaft mode is not recommended for production as of Apache Kafka 2.8/3.0.

## Debugging

Should you need to establish a remote debugging session into a deployed connector, add the following to the `environment` section of the `connect` in the Compose file service:

    - KAFKA_DEBUG=true
    - DEBUG_SUSPEND_FLAG=n
    - JAVA_DEBUG_PORT=*:5005

Also expose the debugging port 5005 under `ports`:

    - 5005:5005

You can then establish a remote debugging session from your IDE on localhost:5005.

## Message output variants

The tutorials above consume messages with `kafkacat` and `jq` from the `quay.io/debezium/tooling` image and print only the `payload` of each message.
The commands below use the MySQL topic `dbserver1.inventory.customers`; replace the topic name to consume messages of another topic.
The `--network` option assumes the topology was started from the `tutorial` directory, as Compose names the network after the directory.

Print the complete message including its schema:

```shell
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq ."
```

Print the message key followed by the message value (both payload only):

```shell
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -f '%k\n%s\n' -t dbserver1.inventory.customers | jq -c .payload"
```

Print only the operation type and the row state before and after the change:

```shell
docker run --rm --tty --network tutorial_default quay.io/debezium/tooling:2.0 \
    bash -c "kafkacat -b kafka:9092 -C -o beginning -q -u -t dbserver1.inventory.customers | jq -c '.payload | {op, before, after}'"
```

# IoTDB JDSL Extension

An MQTT broker extension that maps published JSON payloads to table-model records in IoTDB using configurable JDSL templates.

## Requirements

- Java 11 or newer
- Maven 3.8 or newer
- A compatible HiveMQ broker
- An IoTDB server with the table session endpoint enabled

## Build and test

Run the focused unit suite and build the extension distribution:

```powershell
mvn clean verify
```

The build produces `target/hivemq-iotdb-jdsl-extension-1.0.0-SNAPSHOT-distribution.zip`. The unit tests do not require a running broker or IoTDB server.

## Configure

Extract the distribution into the broker's `extensions` directory. Update `iotdb.xml` with the server address, RPC port, username, password, and connection pool size. Keep credentials private and restrict network access to the configured endpoint.

Edit `template.json` to define topic patterns, payload mappings, target database and table names, tag columns, and retention. Numeric and boolean values are stored as `DOUBLE`; string values use `STRING`. The extension creates configured databases and tables when it connects.

The included example accepts a JSON payload on `jdsl/test_iot` and maps its device and point fields into a table-model record. Replace it with the topics and mappings used by your deployment.

## Components

The parser dependency in `lib/` and the native parser libraries in the extension resources are required by the template engine. They are included for reproducible builds and deployment.

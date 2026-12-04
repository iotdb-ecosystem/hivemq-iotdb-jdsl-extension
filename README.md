# HiveMQ IoTDB JDSL Extension

English | [中文](README_ZH.md)

A HiveMQ 4 extension that maps MQTT JSON payloads to Tree- or Table-model records with JDSL templates over the session API (Thrift RPC, port 6667).

[![CI](https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension/actions/workflows/ci.yml)

## What it does

- Matches each publish topic against the patterns in `template.json` and renders the matching `payloadTemplate` with the JDSL parser.
- In Table mode, selects the configured database with `USE <dbName>` and writes one row per publish with `INSERT INTO <sTableName>_<type> ... VALUES (NOW(), ...)`.
- In Tree mode, maps the database, stable table, child table, and tag values to a device path and writes the value measurement.
- Creates the configured databases and schema when it connects; numeric and boolean values are stored as `DOUBLE`, strings as `STRING`.
- Uses the configured model-specific session pool with `poolSize` sessions to the endpoint in `iotdb.xml`.

## Compatibility

| Server release | Data models | Protocol | JDK |
|---|---|---|---|
| 2.x | Tree and Table | Session API (Thrift RPC, `iotdb-session` 2.0.8, default port 6667) | Java 11 or newer |

- HiveMQ extension SDK 4.4.0 (`provided`), fastjson, dom4j and Caffeine for template parsing and caching.
- The JDSL parser jar is vendored in `lib-repo/` and its native libraries are x86-64 builds for Linux, macOS and Windows; on other architectures template rendering has no native build.

## Build

Prerequisites: a JDK 11 or newer and Maven 3.8 or newer. CI builds with Temurin 11.

```sh
git clone https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension.git
cd hivemq-iotdb-jdsl-extension
mvn -B -ntp verify
```

The vendored parser is published through the in-repository `file://` Maven repository `lib-repo/`, so the clone builds without any manual `install-file` step. The build produces `target/hivemq-iotdb-jdsl-extension-1.0.0-SNAPSHOT-distribution.zip`.

## Test

```sh
mvn -B -ntp verify
```

Six unit tests cover template matching, SQL generation and database selection against mocked sessions; no broker and no IoTDB instance are needed, and this is exactly the command CI runs. The one test that renders a template with the real JDSL parser is skipped when the platform has no matching native build.

## Configuration

| Key in `iotdb.xml` | Default | Meaning |
|---|---|---|
| `ip` | `127.0.0.1` | IoTDB endpoint host |
| `port` | `6667` | Thrift RPC port |
| `username`, `password` | `root`, `change-me` | Server credentials |
| `model` | `table` | Data model: `table` or `tree` |
| `poolSize` | `4` | Session pool size |

Table mode creates typed tables and applies `keep` as the table TTL. Tree mode creates databases under `root.<dbName>`, then maps each record to `root.<dbName>.<sTableName>_<type>.<tableName>.<tagName>_<tagValue>.value`. Characters other than ASCII letters and digits in tag path nodes are encoded as `_xHHHH_` sequences, with supplementary code points encoded as `_uHHHHHH_`. The `keep` setting is not applied in Tree mode.

| Key in `template.json` | Meaning |
|---|---|
| `dbName` | Target database |
| `sTableName` | Base table name; the value type is appended (`stb_iot_double`) |
| `tableName` | Per-row table-name template, for example `$pointName$` |
| `tagsMap` | Payload fields mapped to TAG columns |
| `keep` | Retention in days |
| `payloadTemplate` | JSON template rendered with `$name$` placeholders |

```json
"jdsl/test_iot": {
  "dbName": "db",
  "sTableName": "stb_iot",
  "tableName": "$pointName$",
  "keep": 365,
  "tagsMap": {"device": "$device$"},
  "payloadTemplate": "{\"device\":\"$device$\",\"point\":{\"pointName\":\"$pointName$\",\"value\":[\"$value$\"]}}",
  "value": "$value$"
}
```

## Usage

```sh
unzip target/hivemq-iotdb-jdsl-extension-1.0.0-SNAPSHOT-distribution.zip -d /opt/hivemq/extensions
# edit iotdb.xml and template.json in /opt/hivemq/extensions/iotdb-jdsl-extension/
# then restart or reload the broker
```

The shipped template accepts `{"device":"d1","point":{"pointName":"sunshine","value":[92]}}` on `jdsl/test_iot/sensor` and writes one row into the table database.

## Project status

Upstream candidate. Intended for the HiveMQ community extensions; maintainers of that catalog are welcome to adopt this code — open an issue and we will transfer or co-maintain it.

## License

Apache-2.0. See [LICENSE.txt](LICENSE.txt).


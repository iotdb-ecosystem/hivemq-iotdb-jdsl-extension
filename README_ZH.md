# HiveMQ IoTDB JDSL Extension

[English](README.md) | 中文

一个 HiveMQ 4 扩展，通过 session API（Thrift RPC，端口 6667）把 MQTT JSON 负载按 JDSL 模板映射成 Tree 或 Table 模型记录。

[![CI](https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension/actions/workflows/ci.yml)

## 功能说明

- 把每个发布 topic 与 `template.json` 中的模式匹配，并用 JDSL 解析器渲染对应的 `payloadTemplate`。
- Table 模式先以 `USE <dbName>` 选择数据库，再为每条发布写入一行 `INSERT INTO <sTableName>_<type> ... VALUES (NOW(), ...)`。
- Tree 模式将数据库、稳定表、子表和标签值映射到设备路径，并写入 value 测点。
- 连接时创建配置的数据库与 schema；数值及布尔值存为 `DOUBLE`，字符串存为 `STRING`。
- 根据 `iotdb.xml` 的模型设置使用对应的 session pool，连接到配置端点。

## 兼容性

| 服务端版本 | 数据模型 | 协议 | JDK |
|---|---|---|---|
| 2.x | Tree 与 Table | Session API（Thrift RPC，`iotdb-session` 2.0.8，默认端口 6667） | Java 11 及以上 |

- HiveMQ 扩展 SDK 4.4.0（`provided`），fastjson、dom4j 与 Caffeine 用于模板解析与缓存。
- JDSL 解析器 jar 以 vendor 方式放在 `lib-repo/`，其本地库是 Linux、macOS 与 Windows 的 x86-64 构建；其它架构上没有可用的本地库。

## 构建

前置条件：JDK 11 及以上、Maven 3.8 及以上。CI 使用 Temurin 11 构建。

```sh
git clone https://github.com/iotdb-ecosystem/hivemq-iotdb-jdsl-extension.git
cd hivemq-iotdb-jdsl-extension
mvn -B -ntp verify
```

vendor 的解析器通过仓库内的 `file://` Maven 仓库 `lib-repo/` 提供，因此克隆后无需手工执行 `install-file`。构建产出 `target/hivemq-iotdb-jdsl-extension-1.0.0-SNAPSHOT-distribution.zip`。

## 测试

```sh
mvn -B -ntp verify
```

6 个单元测试覆盖模板匹配、SQL 生成以及针对 mock session 的数据库选择；不需要 broker，也不需要 IoTDB 实例，这正是 CI 执行的命令。唯一需要使用真实 JDSL 解析器渲染模板的测试，在平台没有匹配的本地库时会被跳过。

## 配置

| `iotdb.xml` 配置项 | 默认值 | 含义 |
|---|---|---|
| `ip` | `127.0.0.1` | IoTDB 端点主机 |
| `port` | `6667` | Thrift RPC 端口 |
| `username`、`password` | `root`、`change-me` | 服务端凭据 |
| `model` | `table` | 数据模型，可选 `table` 或 `tree` |
| `poolSize` | `4` | session 池大小 |

Table 模式会创建带类型的表，并将 `keep` 用作表 TTL。Tree 模式在 `root.<dbName>` 下创建数据库，再将每条记录映射到 `root.<dbName>.<sTableName>_<type>.<tableName>.<tagName>_<tagValue>.value`。标签路径节点中非 ASCII 字母和数字的字符会编码为 `_xHHHH_` 序列，补充平面字符会编码为 `_uHHHHHH_`。Tree 模式不应用 `keep` 配置。

| `template.json` 配置项 | 含义 |
|---|---|
| `dbName` | 目标数据库 |
| `sTableName` | 基础表名，会追加值类型（如 `stb_iot_double`） |
| `tableName` | 每行的表名模板，例如 `$pointName$` |
| `tagsMap` | 映射为 TAG 列的负载字段 |
| `keep` | 保留天数 |
| `payloadTemplate` | 用 `$name$` 占位符渲染的 JSON 模板 |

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

## 使用

```sh
unzip target/hivemq-iotdb-jdsl-extension-1.0.0-SNAPSHOT-distribution.zip -d /opt/hivemq/extensions
# 编辑 /opt/hivemq/extensions/iotdb-jdsl-extension/ 下的 iotdb.xml 与 template.json
# 然后重启或重新加载 broker
```

随附模板接受 `jdsl/test_iot/sensor` 上的 `{"device":"d1","point":{"pointName":"sunshine","value":[92]}}`，并在数据库中写入一行。

## 项目状态

上游候选项目。计划进入 HiveMQ 社区扩展目录；该目录的维护者欢迎接收本代码——请提交 issue，我们会转移代码或共同维护。

## 许可证

Apache-2.0，详见 [LICENSE.txt](LICENSE.txt)。


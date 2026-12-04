package com.huskar_t;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.huskar_t.jdsl.CParseResult;
import com.huskar_t.jdsl.Config;
import com.huskar_t.jdsl.JDSL;
import com.huskar_t.jdsl.ParseResult;
import org.apache.iotdb.isession.pool.ISessionPool;
import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.pool.ITableSessionPool;
import org.apache.iotdb.session.pool.SessionPool;
import org.apache.iotdb.session.pool.TableSessionPoolBuilder;
import org.apache.tsfile.enums.TSDataType;
import org.dom4j.Element;
import org.dom4j.io.SAXReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class IoTDBJDSL implements TelemetrySink {
    private static final Logger log = LoggerFactory.getLogger(IoTDBJDSL.class);
    private static final int DEFAULT_PORT = 6667;
    private static final int DEFAULT_POOL_SIZE = 4;
    private static final long CONNECTION_TIMEOUT_MS = 10000;
    private static final long SESSION_WAIT_TIMEOUT_MS = 10000;
    private static final long QUERY_TIMEOUT_MS = 10000;

    private final String basePath;
    private final String ip;
    private final int port;
    private final String username;
    private final String password;
    private final String model;
    private final int poolSize;
    private final Map<String, Template> templates = new HashMap<>();
    private final List<String[]> topics = new ArrayList<>();
    private final Map<String, TableSchema> schemas = new LinkedHashMap<>();
    private final Cache<String, TopicMath[]> cache = Caffeine.newBuilder()
            .expireAfterAccess(30, TimeUnit.MINUTES)
            .build();

    private final JDSL jdsl;
    private ISessionPool treeSessionPool;
    private ITableSessionPool sessionPool;
    private final Set<String> treeTimeseries = new HashSet<>();

    public IoTDBJDSL(String basePath) throws Exception {
        this.basePath = basePath;
        Element root = new SAXReader().read(new File(basePath, "iotdb.xml")).getRootElement();
        this.ip = requiredText(root, "ip");
        String portText = root.elementTextTrim("port");
        this.port = portText == null || portText.isEmpty() ? DEFAULT_PORT : Integer.parseInt(portText);
        this.username = requiredText(root, "username");
        this.password = requiredText(root, "password");
        String configuredModel = root.elementTextTrim("model");
        this.model = configuredModel == null || configuredModel.isEmpty() ? "table" : configuredModel.toLowerCase(Locale.ROOT);
        if (!"table".equals(this.model) && !"tree".equals(this.model)) {
            throw new IllegalArgumentException("IoTDB model must be table or tree");
        }
        String poolSizeText = root.elementTextTrim("poolSize");
        this.poolSize = poolSizeText == null || poolSizeText.isEmpty()
                ? DEFAULT_POOL_SIZE
                : Integer.parseInt(poolSizeText);
        if (this.port < 1 || this.port > 65535) {
            throw new IllegalArgumentException("IoTDB port must be between 1 and 65535");
        }
        if (this.poolSize < 1) {
            throw new IllegalArgumentException("IoTDB poolSize must be greater than zero");
        }
        this.jdsl = new JDSL(basePath);
        readTemplate();
    }

    private static String requiredText(Element root, String elementName) {
        String text = root.elementTextTrim(elementName);
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("IoTDB connection setting is required: " + elementName);
        }
        return text;
    }

    private void readTemplate() throws Exception {
        JSONObject template = JSON.parseObject(readJsonFile(
                this.basePath + File.separator + "template.json"));
        Iterator<String> topicNames = template.keySet().iterator();
        while (topicNames.hasNext()) {
            String topic = topicNames.next();
            Config config = template.getObject(topic, Config.class);
            String[] topicItems = topic.split("/");
            validateTopic(topic, topicItems);

            CParseResult parsed = jdsl.ParseJson(config);
            String database = IoTDBSql.requireIdentifier(config.dbName, "database");
            String stableName = IoTDBSql.requireIdentifier(config.sTableName, "super-table");
            List<String> tagNames = resolveTagNames(config, parsed.result);
            if (!"tree".equals(model)) {
                addSchema(database, stableName + "_double", tagNames, false, config.keep);
                addSchema(database, stableName + "_string", tagNames, true, config.keep);
            }
            this.templates.put(topic, new Template(parsed.result, database, stableName, tagNames));
            this.topics.add(topicItems);
        }
    }

    private static String readJsonFile(String fileName) throws IOException {
        return Files.readString(new File(fileName).toPath());
    }

    private static void validateTopic(String topic, String[] topicItems) throws Exception {
        for (int index = 0; index < topicItems.length; index++) {
            if ("#".equals(topicItems[index]) && index != topicItems.length - 1) {
                throw new Exception("topics defined error: " + topic);
            }
        }
    }

    private static List<String> resolveTagNames(Config config, ParseResult parsed) {
        List<String> configuredNames = new ArrayList<>();
        if (config.tagsMap != null) {
            configuredNames.addAll(config.tagsMap.keySet());
        }
        Collections.sort(configuredNames);
        String[] templateValues = parsed.tagsTemplateStr == null ? new String[0] : parsed.tagsTemplateStr;
        Set<String> used = new HashSet<>();
        List<String> orderedNames = new ArrayList<>(templateValues.length);
        for (String templateValue : templateValues) {
            String matchedName = null;
            for (String name : configuredNames) {
                if (!used.contains(name) && Objects.equals(config.tagsMap.get(name), templateValue)) {
                    matchedName = name;
                    break;
                }
            }
            if (matchedName == null) {
                throw new IllegalArgumentException("JDSL tag definition could not be matched to a configured tag");
            }
            IoTDBSql.requireIdentifier(matchedName, "tag");
            if ("time".equalsIgnoreCase(matchedName) || "child_table".equalsIgnoreCase(matchedName)
                    || "value".equalsIgnoreCase(matchedName)) {
                throw new IllegalArgumentException("IoTDB tag name is reserved: " + matchedName);
            }
            used.add(matchedName);
            orderedNames.add(matchedName);
        }
        if (used.size() != configuredNames.size()) {
            throw new IllegalArgumentException("Every configured JDSL tag must be represented in tagsTemplateStr");
        }
        return orderedNames;
    }

    private void addSchema(String database,
                           String table,
                           List<String> tagNames,
                           boolean stringValue,
                           Integer keepDays) {
        String key = database + "." + table;
        TableSchema schema = new TableSchema(database, table, tagNames, stringValue, keepDays);
        TableSchema existing = schemas.putIfAbsent(key, schema);
        if (existing != null && !existing.matches(schema)) {
            throw new IllegalArgumentException("Conflicting JDSL configurations map to IoTDB table " + key);
        }
    }

    @Override
    public boolean connect() {
        try {
            if ("tree".equals(model)) {
                treeSessionPool = new SessionPool.Builder()
                        .nodeUrls(Collections.singletonList(ip + ":" + port))
                        .user(username)
                        .password(password)
                        .maxSize(poolSize)
                        .connectionTimeoutInMs((int) CONNECTION_TIMEOUT_MS)
                        .waitToGetSessionTimeoutInMs(SESSION_WAIT_TIMEOUT_MS)
                        .queryTimeoutInMs(QUERY_TIMEOUT_MS)
                        .build();
                Set<String> createdDatabases = new HashSet<>();
                for (Template template : templates.values()) {
                    if (createdDatabases.add(template.database)) {
                        treeSessionPool.executeNonQueryStatement("CREATE DATABASE IF NOT EXISTS "
                                + IoTDBSql.treeDatabase(template.database));
                    }
                }
                return true;
            }
            sessionPool = new TableSessionPoolBuilder()
                    .nodeUrls(Collections.singletonList(ip + ":" + port))
                    .user(username)
                    .password(password)
                    .maxSize(poolSize)
                    .connectionTimeoutInMs((int) CONNECTION_TIMEOUT_MS)
                    .waitToGetSessionTimeoutInMs(SESSION_WAIT_TIMEOUT_MS)
                    .queryTimeoutInMs(QUERY_TIMEOUT_MS)
                    .build();
            try (ITableSession session = sessionPool.getSession()) {
                Set<String> createdDatabases = new HashSet<>();
                for (TableSchema schema : schemas.values()) {
                    if (createdDatabases.add(schema.database)) {
                        session.executeNonQueryStatement(IoTDBSql.createDatabase(schema.database));
                    }
                    session.executeNonQueryStatement(IoTDBSql.useDatabase(schema.database));
                    session.executeNonQueryStatement(IoTDBSql.createTable(
                            schema.table, schema.tagNames, schema.stringValue, schema.keepDays));
                }
            }
            return true;
        } catch (Exception e) {
            log.error("Could not connect to IoTDB or initialize configured tables", e);
            close();
            return false;
        }
    }

    @Override
    public boolean saveData(String topic, String payload) {
        TopicMath[] matchedTopics = matchedTopics(topic);
        if (matchedTopics.length == 0 || ("tree".equals(model) ? treeSessionPool == null : sessionPool == null)) {
            return false;
        }
        if ("tree".equals(model)) {
            return saveTreeData(matchedTopics, payload);
        }
        try (ITableSession session = sessionPool.getSession()) {
            String currentDatabase = null;
            for (TopicMath matchedTopic : matchedTopics) {
                Template template = templates.get(matchedTopic.topic);
                String[] statements = jdsl.Read(template.parseResult, payload, matchedTopic.templateValue);
                for (String statement : statements) {
                    IoTDBSql.ImportRecord record = IoTDBSql.parseImport(statement);
                    if (!template.database.equals(record.getDatabase())) {
                        throw new IllegalArgumentException("JDSL output database differs from its template");
                    }
                    String expectedTable = template.stableName + (record.isStringValue() ? "_string" : "_double");
                    if (!expectedTable.equals(record.getTable())) {
                        throw new IllegalArgumentException("JDSL output table differs from its template");
                    }
                    if (!record.getDatabase().equals(currentDatabase)) {
                        session.executeNonQueryStatement(IoTDBSql.useDatabase(record.getDatabase()));
                        currentDatabase = record.getDatabase();
                    }
                    session.executeNonQueryStatement(IoTDBSql.insert(record, template.tagNames));
                }
            }
            return true;
        } catch (Exception e) {
            log.error("Save data to IoTDB failed", e);
            return false;
        }
    }

    private boolean saveTreeData(TopicMath[] matchedTopics, String payload) {
        try {
            for (TopicMath matchedTopic : matchedTopics) {
                Template template = templates.get(matchedTopic.topic);
                String[] statements = jdsl.Read(template.parseResult, payload, matchedTopic.templateValue);
                for (String statement : statements) {
                    IoTDBSql.ImportRecord record = IoTDBSql.parseImport(statement);
                    if (!template.database.equals(record.getDatabase())) {
                        throw new IllegalArgumentException("JDSL output database differs from its template");
                    }
                    String expectedTable = template.stableName + (record.isStringValue() ? "_string" : "_double");
                    if (!expectedTable.equals(record.getTable())) {
                        throw new IllegalArgumentException("JDSL output table differs from its template");
                    }
                    String devicePath = IoTDBSql.treeDevicePath(record, template.tagNames);
                    String timeseriesPath = devicePath + ".value";
                    synchronized (treeTimeseries) {
                        if (!treeTimeseries.contains(timeseriesPath)) {
                            treeSessionPool.executeNonQueryStatement(
                                    IoTDBSql.createTreeTimeseries(devicePath, record.isStringValue()));
                            treeTimeseries.add(timeseriesPath);
                        }
                    }
                    treeSessionPool.insertRecord(devicePath, System.currentTimeMillis(),
                            Collections.singletonList("value"),
                            Collections.singletonList(record.isStringValue() ? TSDataType.STRING : TSDataType.DOUBLE),
                            Collections.singletonList(record.getTypedValue()));
                }
            }
            return true;
        } catch (Exception e) {
            log.error("Save data to IoTDB failed", e);
            return false;
        }
    }

    private TopicMath[] matchedTopics(String topic) {
        TopicMath[] cached = cache.getIfPresent(topic);
        if (cached != null) {
            return cached;
        }
        String[] topicItems = topic.split("/");
        List<TopicMath> matches = new ArrayList<>();
        for (String[] templateTopic : topics) {
            boolean hasMultiLevelWildcard = templateTopic.length > 0
                    && "#".equals(templateTopic[templateTopic.length - 1]);
            if (topicItems.length < templateTopic.length - (hasMultiLevelWildcard ? 1 : 0)
                    || (!hasMultiLevelWildcard && topicItems.length != templateTopic.length)) {
                continue;
            }
            TopicMath match = new TopicMath();
            boolean matched = true;
            for (int index = 0; index < templateTopic.length; index++) {
                String templateItem = templateTopic[index];
                if ("#".equals(templateItem) || "*".equals(templateItem)) {
                    break;
                }
                if ("+".equals(templateItem)) {
                    continue;
                }
                if (isTemplate(templateItem)) {
                    match.templateValue.put(templateItem, topicItems[index]);
                } else if (!templateItem.equals(topicItems[index])) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                match.topic = String.join("/", templateTopic);
                matches.add(match);
            }
        }
        TopicMath[] result = matches.toArray(new TopicMath[0]);
        cache.put(topic, result);
        return result;
    }

    private static boolean isTemplate(String value) {
        return value.length() > 2 && value.charAt(0) == '$' && value.charAt(value.length() - 1) == '$';
    }

    @Override
    public void close() {
        if (treeSessionPool != null) {
            treeSessionPool.close();
            treeSessionPool = null;
        }
        if (sessionPool != null) {
            sessionPool.close();
            sessionPool = null;
        }
        treeTimeseries.clear();
    }

    private static final class Template {
        private final ParseResult parseResult;
        private final String database;
        private final String stableName;
        private final List<String> tagNames;

        private Template(ParseResult parseResult,
                         String database,
                         String stableName,
                         List<String> tagNames) {
            this.parseResult = parseResult;
            this.database = database;
            this.stableName = stableName;
            this.tagNames = Collections.unmodifiableList(new ArrayList<>(tagNames));
        }
    }

    private static final class TableSchema {
        private final String database;
        private final String table;
        private final List<String> tagNames;
        private final boolean stringValue;
        private final Integer keepDays;

        private TableSchema(String database,
                            String table,
                            List<String> tagNames,
                            boolean stringValue,
                            Integer keepDays) {
            this.database = database;
            this.table = table;
            this.tagNames = new ArrayList<>(tagNames);
            this.stringValue = stringValue;
            this.keepDays = keepDays;
        }

        private boolean matches(TableSchema other) {
            return database.equals(other.database)
                    && table.equals(other.table)
                    && new HashSet<>(tagNames).equals(new HashSet<>(other.tagNames))
                    && stringValue == other.stringValue
                    && Objects.equals(keepDays, other.keepDays);
        }
    }
}

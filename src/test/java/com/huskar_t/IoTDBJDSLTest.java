package com.huskar_t;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.apache.iotdb.isession.ITableSession;
import org.apache.iotdb.isession.pool.ISessionPool;
import org.apache.iotdb.isession.pool.ITableSessionPool;
import org.apache.iotdb.session.pool.TableSessionPoolBuilder;
import org.apache.tsfile.enums.TSDataType;
import com.sun.jna.NativeLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class IoTDBJDSLTest {

    @TempDir
    Path tempDirectory;

    @Test
    void loadsTableSessionClientWithoutConnectingToIoTDB() {
        assertNotNull(new TableSessionPoolBuilder());
    }

    @Test
    void restoresDatabaseSelectionWhenRealTemplateWritesToEarlierDatabase() throws Exception {
        assumeTrue(nativeParserAvailable(), "JDSL native parser has no build for "
                + System.getProperty("os.name") + "/" + System.getProperty("os.arch")
                + "; the bundled libraries are x86-64 builds");
        System.setProperty("jna.encoding", "GBK");
        Path extensionHome = Files.createDirectory(tempDirectory.resolve("extension"));
        Files.write(extensionHome.resolve("iotdb.xml"), Arrays.asList(
                "<iotdb><ip>localhost</ip><port>6667</port>",
                "<username>root</username><password>root</password></iotdb>"), StandardCharsets.UTF_8);

        JSONObject templates = JSON.parseObject(readResource("/template.json"));
        JSONObject baseTemplate = templates.getJSONObject("jdsl/test_iot");
        templates.clear();
        templates.put("jdsl/test_iot/#", cloneJson(baseTemplate));
        templates.put("jdsl/+/sensor", cloneJson(baseTemplate));
        templates.put("jdsl/#", cloneJson(baseTemplate));

        String initialJson = JSON.toJSONString(templates);
        List<String> parserOrder = new ArrayList<>(JSON.parseObject(initialJson).keySet());
        String[] databases = {"database_a", "database_b", "database_a"};
        for (int index = 0; index < parserOrder.size(); index++) {
            templates.getJSONObject(parserOrder.get(index)).put("dbName", databases[index]);
        }
        String orderedTemplate = JSON.toJSONString(templates);
        assertEquals(parserOrder, new ArrayList<>(JSON.parseObject(orderedTemplate).keySet()));
        Files.write(extensionHome.resolve("template.json"), orderedTemplate.getBytes(StandardCharsets.UTF_8));

        List<String> statements = new ArrayList<>();
        ITableSession session = proxy(ITableSession.class, (proxy, method, args) -> {
            if ("executeNonQueryStatement".equals(method.getName())) {
                statements.add((String) args[0]);
            }
            return null;
        });
        ITableSessionPool pool = proxy(ITableSessionPool.class, (proxy, method, args) -> {
            if ("getSession".equals(method.getName())) {
                return session;
            }
            return null;
        });

        IoTDBJDSL database = new IoTDBJDSL(extensionHome.toString());
        Field sessionPool = IoTDBJDSL.class.getDeclaredField("sessionPool");
        sessionPool.setAccessible(true);
        sessionPool.set(database, pool);

        assertTrue(database.saveData("jdsl/test_iot/sensor",
                "{\"device\":\"d1\",\"point\":{\"pointName\":\"sunshine\",\"value\":[92]}}"));

        List<String> selectedDatabases = new ArrayList<>();
        int insertCount = 0;
        for (String statement : statements) {
            if (statement.startsWith("USE ")) {
                selectedDatabases.add(statement.substring("USE ".length()));
            } else {
                assertTrue(statement.startsWith("INSERT INTO stb_iot_double "));
                assertTrue(statement.endsWith("VALUES (NOW(), 't_sunshine', 'd1', 92)"));
                insertCount++;
            }
        }
        assertEquals(Arrays.asList("database_a", "database_b", "database_a"), selectedDatabases);
        assertEquals(3, insertCount);
        database.close();
    }

    @Test
    void writesTreeModelRecordsThroughTreeSessionPool() throws Exception {
        assumeTrue(nativeParserAvailable(), "JDSL native parser has no build for "
                + System.getProperty("os.name") + "/" + System.getProperty("os.arch")
                + "; the bundled libraries are x86-64 builds");
        System.setProperty("jna.encoding", "GBK");
        Path extensionHome = Files.createDirectory(tempDirectory.resolve("tree-extension"));
        Files.write(extensionHome.resolve("iotdb.xml"), Arrays.asList(
                "<iotdb><ip>localhost</ip><port>6667</port>",
                "<username>root</username><password>root</password><model>tree</model></iotdb>"),
                StandardCharsets.UTF_8);
        JSONObject templates = JSON.parseObject(readResource("/template.json"));
        JSONObject baseTemplate = cloneJson(templates.getJSONObject("jdsl/test_iot"));
        templates.clear();
        templates.put("jdsl/test_iot/#", baseTemplate);
        Files.write(extensionHome.resolve("template.json"),
                JSON.toJSONString(templates).getBytes(StandardCharsets.UTF_8));

        List<String> statements = new ArrayList<>();
        List<Object[]> inserts = new ArrayList<>();
        ISessionPool pool = proxy(ISessionPool.class, (proxy, method, args) -> {
            if ("executeNonQueryStatement".equals(method.getName())) {
                statements.add((String) args[0]);
            } else if ("insertRecord".equals(method.getName()) && args.length == 5) {
                inserts.add(args);
            }
            return null;
        });

        IoTDBJDSL sink = new IoTDBJDSL(extensionHome.toString());
        Field treeSessionPool = IoTDBJDSL.class.getDeclaredField("treeSessionPool");
        treeSessionPool.setAccessible(true);
        treeSessionPool.set(sink, pool);

        assertTrue(sink.saveData("jdsl/test_iot/sensor",
                "{\"device\":\"d1\",\"point\":{\"pointName\":\"sunshine\",\"value\":[92]}}"));
        assertEquals(Arrays.asList(
                "CREATE TIMESERIES IF NOT EXISTS root.db.stb_iot_double.t_sunshine.device_d1.value "
                        + "WITH DATATYPE=DOUBLE, ENCODING=GORILLA"), statements);
        assertEquals(1, inserts.size());
        assertEquals("root.db.stb_iot_double.t_sunshine.device_d1", inserts.get(0)[0]);
        assertEquals(Collections.singletonList("value"), inserts.get(0)[2]);
        assertEquals(Collections.singletonList(TSDataType.DOUBLE), inserts.get(0)[3]);
        assertEquals(Collections.singletonList(92.0d), inserts.get(0)[4]);
        sink.close();
    }

    private static boolean nativeParserAvailable() {
        try {
            NativeLibrary.addSearchPath("jdsl", Path.of("src", "main", "resources").toAbsolutePath().toString());
            NativeLibrary.getInstance("jdsl");
            return true;
        } catch (LinkageError missingBuild) {
            return false;
        }
    }

    private static JSONObject cloneJson(JSONObject object) {
        return JSON.parseObject(JSON.toJSONString(object));
    }

    private static String readResource(String name) throws IOException {
        try (InputStream input = IoTDBJDSLTest.class.getResourceAsStream(name)) {
            if (input == null) {
                throw new IOException("Missing test resource " + name);
            }
            byte[] buffer = new byte[8192];
            StringBuilder contents = new StringBuilder();
            int count;
            while ((count = input.read(buffer)) >= 0) {
                contents.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
            }
            return contents.toString();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
}

package com.huskar_t;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IoTDBSqlTest {

    @Test
    void createsTableModelSchemaWithTtlInMilliseconds() {
        assertEquals(
                "CREATE TABLE IF NOT EXISTS readings_double (child_table STRING TAG, device STRING TAG, "
                        + "region STRING TAG, value DOUBLE FIELD) WITH (TTL=31536000000)",
                IoTDBSql.createTable("readings_double", Arrays.asList("device", "region"), false, 365));
    }

    @Test
    void parsesNumericImportAndMapsTagsToTableModelColumns() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t_sunshine USING db.stb_double TAGS (\"d1\", \"west\") VALUES (now,92.5)");

        assertEquals("db", record.getDatabase());
        assertEquals("t_sunshine", record.getChildTable());
        assertEquals("stb_double", record.getTable());
        assertEquals(Arrays.asList("d1", "west"), record.getTagValues());
        assertFalse(record.isStringValue());
        assertEquals(
                "INSERT INTO stb_double (time, child_table, device, region, value) "
                        + "VALUES (NOW(), 't_sunshine', 'd1', 'west', 92.5)",
                IoTDBSql.insert(record, Arrays.asList("device", "region")));
    }

    @Test
    void parsesAndEscapesStringImports() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t_zone USING db.stb_string TAGS (\"temperature\") VALUES (now,'sensor''s value')");

        assertTrue(record.isStringValue());
        assertEquals("sensor's value", record.getTypedValue());
        assertEquals(
                "INSERT INTO stb_string (time, child_table, type, value) "
                        + "VALUES (NOW(), 't_zone', 'temperature', 'sensor''s value')",
                IoTDBSql.insert(record, Collections.singletonList("type")));
    }

    @Test
    void mapsTableImportToTreePathAndTimeseries() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t_sunshine USING db.stb_iot_double TAGS (\"d1\", \"west zone\") VALUES (now,92.5)");

        assertEquals("root.db.stb_iot_double.t_sunshine.device_d1.region_west_x0020_zone",
                IoTDBSql.treeDevicePath(record, Arrays.asList("device", "region")));
        assertEquals("CREATE TIMESERIES IF NOT EXISTS root.db.stb_iot_double.t_sunshine.device_d1.region_west_x0020_zone.value "
                        + "WITH DATATYPE=DOUBLE, ENCODING=GORILLA",
                IoTDBSql.createTreeTimeseries(
                        IoTDBSql.treeDevicePath(record, Arrays.asList("device", "region")), false));
        assertEquals(92.5d, record.getTypedValue());
    }

    @Test
    void mapsStringImportToStringMeasurement() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t_zone USING db.stb_string TAGS (\"sensor\") VALUES (now,'zone')");

        assertEquals("CREATE TIMESERIES IF NOT EXISTS root.db.stb_string.t_zone.type_sensor.value "
                        + "WITH DATATYPE=STRING, ENCODING=PLAIN",
                IoTDBSql.createTreeTimeseries(
                        IoTDBSql.treeDevicePath(record, Collections.singletonList("type")), true));
    }

    @Test
    void escapesUnderscoresInTreePathNodes() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t_zone USING db.stb_string TAGS (\"west_zone\") VALUES (now,'zone')");

        assertEquals("root.db.stb_string.t_zone.sensor_x005F_name_west_x005F_zone",
                IoTDBSql.treeDevicePath(record, Collections.singletonList("sensor_name")));
    }

    @Test
    void rejectsMismatchedTreeTagCountAndUnsafeDatabaseName() {
        IoTDBSql.ImportRecord record = IoTDBSql.parseImport(
                "IMPORT INTO db.t USING db.stb_double TAGS (\"tag\") VALUES (now,1)");

        assertThrows(IllegalArgumentException.class,
                () -> IoTDBSql.treeDevicePath(record, Collections.emptyList()));
        assertThrows(IllegalArgumentException.class,
                () -> IoTDBSql.treeDatabase("db;DROP"));
    }

    @Test
    void rejectsMalformedStatementsAndUnsafeIdentifiers() {
        assertThrows(IllegalArgumentException.class,
                () -> IoTDBSql.parseImport("IMPORT INTO db.t USING db.stb_string TAGS (\"tag\") VALUES (now,'bad's)"));
        assertThrows(IllegalArgumentException.class,
                () -> IoTDBSql.parseImport("IMPORT INTO db;DROP.t USING db.stb_double TAGS () VALUES (now,1)"));
        assertThrows(IllegalArgumentException.class,
                () -> IoTDBSql.insert(IoTDBSql.parseImport(
                        "IMPORT INTO db.t USING db.stb_double TAGS () VALUES (now,1)"),
                        Collections.singletonList("value")));
    }

}

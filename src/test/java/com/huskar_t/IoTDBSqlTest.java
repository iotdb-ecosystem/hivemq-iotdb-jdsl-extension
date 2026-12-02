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
        assertEquals(
                "INSERT INTO stb_string (time, child_table, type, value) "
                        + "VALUES (NOW(), 't_zone', 'temperature', 'sensor''s value')",
                IoTDBSql.insert(record, Collections.singletonList("type")));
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

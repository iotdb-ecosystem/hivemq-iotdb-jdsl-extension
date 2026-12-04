package com.huskar_t;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

public final class IoTDBSql {
    private static final String IMPORT_PREFIX = "IMPORT INTO ";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

    private IoTDBSql() {
    }

    public static String createDatabase(String database) {
        return "CREATE DATABASE IF NOT EXISTS " + requireIdentifier(database, "database");
    }

    public static String useDatabase(String database) {
        return "USE " + requireIdentifier(database, "database");
    }

    public static String treeDatabase(String database) {
        return "root." + requireIdentifier(database, "database");
    }

    public static String treeDevicePath(ImportRecord record, List<String> tagNames) {
        if (tagNames.size() != record.tagValues.size()) {
            throw new IllegalArgumentException("JDSL tag count does not match the configured tag columns");
        }
        List<String> path = new ArrayList<>();
        path.add("root");
        path.add(requireIdentifier(record.database, "database"));
        path.add(requireIdentifier(record.table, "table"));
        path.add(requireIdentifier(record.childTable, "child table"));
        for (int index = 0; index < tagNames.size(); index++) {
            path.add(encodeTreeNode(tagNames.get(index)) + "_" + encodeTreeNode(record.tagValues.get(index)));
        }
        return String.join(".", path);
    }

    public static String createTreeTimeseries(String devicePath, boolean stringValue) {
        String type = stringValue ? "STRING" : "DOUBLE";
        String encoding = stringValue ? "PLAIN" : "GORILLA";
        return "CREATE TIMESERIES IF NOT EXISTS " + devicePath + ".value WITH DATATYPE=" + type
                + ", ENCODING=" + encoding;
    }

    private static String encodeTreeNode(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Tree path node cannot be empty");
        }
        if (value.isEmpty()) return "_EMPTY_";
        StringBuilder encoded = new StringBuilder();
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint >= 'a' && codePoint <= 'z' || codePoint >= 'A' && codePoint <= 'Z'
                    || codePoint >= '0' && codePoint <= '9') {
                encoded.appendCodePoint(codePoint);
            } else if (codePoint <= 0xffff) {
                encoded.append(String.format("_x%04X_", codePoint));
            } else {
                encoded.append(String.format("_u%06X_", codePoint));
            }
        }
        if (encoded.charAt(0) >= '0' && encoded.charAt(0) <= '9') {
            encoded.insert(0, "n_");
        }
        return encoded.toString();
    }

    public static String createTable(String table,
                                     List<String> tagNames,
                                     boolean stringValue,
                                     Integer keepDays) {
        requireIdentifier(table, "table");
        List<String> columns = new ArrayList<>();
        columns.add("child_table STRING TAG");
        for (String tagName : tagNames) {
            requireTagIdentifier(tagName);
            columns.add(tagName + " STRING TAG");
        }
        columns.add("value " + (stringValue ? "STRING" : "DOUBLE") + " FIELD");

        StringBuilder sql = new StringBuilder("CREATE TABLE IF NOT EXISTS ")
                .append(table)
                .append(" (")
                .append(String.join(", ", columns))
                .append(')');
        if (keepDays != null && keepDays > 0) {
            long ttlMillis = Math.multiplyExact((long) keepDays, 24L * 60L * 60L * 1000L);
            sql.append(" WITH (TTL=").append(ttlMillis).append(')');
        }
        return sql.toString();
    }

    public static ImportRecord parseImport(String statement) {
        if (statement == null || !statement.regionMatches(true, 0, IMPORT_PREFIX, 0, IMPORT_PREFIX.length())) {
            throw new IllegalArgumentException("JDSL output is not an IMPORT INTO statement");
        }
        int usingIndex = findKeyword(statement, " USING ", IMPORT_PREFIX.length());
        int tagsIndex = findKeyword(statement, " TAGS ", usingIndex + " USING ".length());
        int valuesIndex = findKeyword(statement, " VALUES ", tagsIndex + " TAGS ".length());
        if (usingIndex < 0 || tagsIndex < 0 || valuesIndex < 0) {
            throw new IllegalArgumentException("Unsupported JDSL IMPORT INTO statement: " + statement);
        }

        QualifiedName target = splitQualifiedName(statement.substring(IMPORT_PREFIX.length(), usingIndex).trim());
        QualifiedName stable = splitQualifiedName(statement.substring(usingIndex + " USING ".length(), tagsIndex).trim());
        if (!target.database.equals(stable.database)) {
            throw new IllegalArgumentException("JDSL output uses different target and super-table databases");
        }

        Parenthesized tags = parenthesized(statement, tagsIndex + " TAGS ".length());
        if (tags.endIndex > valuesIndex) {
            throw new IllegalArgumentException("Malformed JDSL tag list");
        }
        Parenthesized values = parenthesized(statement, valuesIndex + " VALUES ".length());
        if (!statement.substring(values.endIndex).trim().isEmpty()) {
            throw new IllegalArgumentException("Unexpected text after JDSL values");
        }

        List<String> tagValues = new ArrayList<>();
        for (String tag : splitValues(tags.contents)) {
            if (!tag.isEmpty()) {
                tagValues.add(unquote(tag, '"'));
            }
        }
        List<String> valueTokens = splitValues(values.contents);
        if (valueTokens.size() != 2 || !"now".equalsIgnoreCase(valueTokens.get(0).trim())) {
            throw new IllegalArgumentException("IoTDB sink only supports JDSL's generated now timestamp");
        }

        String valueToken = valueTokens.get(1).trim();
        String valueLiteral;
        boolean stringValue;
        if (valueToken.startsWith("'")) {
            valueLiteral = sqlString(unquote(valueToken, '\''));
            stringValue = true;
        } else if ("true".equalsIgnoreCase(valueToken)) {
            valueLiteral = "1";
            stringValue = false;
        } else if ("false".equalsIgnoreCase(valueToken)) {
            valueLiteral = "0";
            stringValue = false;
        } else if (NUMBER.matcher(valueToken).matches()) {
            valueLiteral = valueToken;
            stringValue = false;
        } else {
            throw new IllegalArgumentException("Unsupported JDSL value literal: " + valueToken);
        }

        return new ImportRecord(target.database, target.name, stable.name, tagValues, valueLiteral, stringValue);
    }

    public static String insert(ImportRecord record, List<String> tagNames) {
        if (tagNames.size() != record.tagValues.size()) {
            throw new IllegalArgumentException("JDSL tag count does not match the configured tag columns");
        }
        requireIdentifier(record.table, "table");

        List<String> columns = new ArrayList<>();
        columns.add("time");
        columns.add("child_table");
        for (String tagName : tagNames) {
            requireTagIdentifier(tagName);
            columns.add(tagName);
        }
        columns.add("value");

        List<String> values = new ArrayList<>();
        values.add("NOW()");
        values.add(sqlString(record.childTable));
        for (String tagValue : record.tagValues) {
            values.add(sqlString(tagValue));
        }
        values.add(record.valueLiteral);
        return "INSERT INTO " + record.table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", values) + ")";
    }

    static String requireIdentifier(String identifier, String description) {
        if (identifier == null || !IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Invalid IoTDB " + description + " identifier: " + identifier);
        }
        return identifier;
    }

    private static void requireTagIdentifier(String tagName) {
        requireIdentifier(tagName, "tag");
        if ("time".equalsIgnoreCase(tagName) || "child_table".equalsIgnoreCase(tagName)
                || "value".equalsIgnoreCase(tagName)) {
            throw new IllegalArgumentException("IoTDB tag name is reserved: " + tagName);
        }
    }

    private static QualifiedName splitQualifiedName(String value) {
        int dot = value.lastIndexOf('.');
        if (dot <= 0 || dot == value.length() - 1 || value.indexOf('.', 0) != dot) {
            throw new IllegalArgumentException("Expected an unquoted database.table name: " + value);
        }
        String database = requireIdentifier(value.substring(0, dot).trim(), "database");
        String name = requireIdentifier(value.substring(dot + 1).trim(), "table");
        return new QualifiedName(database, name);
    }

    private static int findKeyword(String text, String keyword, int start) {
        char quote = 0;
        for (int index = Math.max(0, start); index <= text.length() - keyword.length(); index++) {
            char current = text.charAt(index);
            if (quote != 0) {
                if (current == '\\' && index + 1 < text.length()) {
                    index++;
                } else if (current == quote) {
                    if (index + 1 < text.length() && text.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quote = 0;
                    }
                }
            } else if (current == '\'' || current == '"') {
                quote = current;
            } else if (text.regionMatches(true, index, keyword, 0, keyword.length())) {
                return index;
            }
        }
        return -1;
    }

    private static Parenthesized parenthesized(String text, int start) {
        int open = start;
        while (open < text.length() && Character.isWhitespace(text.charAt(open))) {
            open++;
        }
        if (open >= text.length() || text.charAt(open) != '(') {
            throw new IllegalArgumentException("Expected a parenthesized JDSL clause");
        }
        int depth = 0;
        char quote = 0;
        for (int index = open; index < text.length(); index++) {
            char current = text.charAt(index);
            if (quote != 0) {
                if (current == '\\' && index + 1 < text.length()) {
                    index++;
                } else if (current == quote) {
                    if (index + 1 < text.length() && text.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quote = 0;
                    }
                }
            } else if (current == '\'' || current == '"') {
                quote = current;
            } else if (current == '(') {
                depth++;
            } else if (current == ')' && --depth == 0) {
                return new Parenthesized(text.substring(open + 1, index), index + 1);
            }
        }
        throw new IllegalArgumentException("Unclosed JDSL clause");
    }

    private static List<String> splitValues(String contents) {
        if (contents.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> values = new ArrayList<>();
        int start = 0;
        char quote = 0;
        for (int index = 0; index < contents.length(); index++) {
            char current = contents.charAt(index);
            if (quote != 0) {
                if (current == '\\' && index + 1 < contents.length()) {
                    index++;
                } else if (current == quote) {
                    if (index + 1 < contents.length() && contents.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quote = 0;
                    }
                }
            } else if (current == '\'' || current == '"') {
                quote = current;
            } else if (current == ',') {
                values.add(contents.substring(start, index).trim());
                start = index + 1;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Malformed quoted JDSL value");
        }
        values.add(contents.substring(start).trim());
        return values;
    }

    private static String unquote(String value, char quote) {
        if (value.length() < 2 || value.charAt(0) != quote || value.charAt(value.length() - 1) != quote) {
            throw new IllegalArgumentException("Malformed JDSL string literal: " + value);
        }
        StringBuilder result = new StringBuilder();
        for (int index = 1; index < value.length() - 1; index++) {
            char current = value.charAt(index);
            if (current == quote) {
                if (index + 1 >= value.length() - 1 || value.charAt(index + 1) != quote) {
                    throw new IllegalArgumentException("Malformed JDSL string literal: " + value);
                }
                index++;
            }
            result.append(current);
        }
        return result.toString();
    }

    private static String sqlString(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    public static final class ImportRecord {
        private final String database;
        private final String childTable;
        private final String table;
        private final List<String> tagValues;
        private final String valueLiteral;
        private final boolean stringValue;

        private ImportRecord(String database,
                             String childTable,
                             String table,
                             List<String> tagValues,
                             String valueLiteral,
                             boolean stringValue) {
            this.database = database;
            this.childTable = childTable;
            this.table = table;
            this.tagValues = Collections.unmodifiableList(tagValues);
            this.valueLiteral = valueLiteral;
            this.stringValue = stringValue;
        }

        public String getDatabase() {
            return database;
        }

        public String getChildTable() {
            return childTable;
        }

        public String getTable() {
            return table;
        }

        public List<String> getTagValues() {
            return tagValues;
        }

        public boolean isStringValue() {
            return stringValue;
        }

        public Object getTypedValue() {
            if (stringValue) {
                return unquote(valueLiteral, '\'');
            }
            double value = Double.parseDouble(valueLiteral);
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("Numeric JDSL value is outside the supported range");
            }
            return value;
        }
    }

    private static final class QualifiedName {
        private final String database;
        private final String name;

        private QualifiedName(String database, String name) {
            this.database = database;
            this.name = name;
        }
    }

    private static final class Parenthesized {
        private final String contents;
        private final int endIndex;

        private Parenthesized(String contents, int endIndex) {
            this.contents = contents;
            this.endIndex = endIndex;
        }
    }
}

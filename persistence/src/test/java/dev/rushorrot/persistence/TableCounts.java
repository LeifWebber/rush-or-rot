package dev.rushorrot.persistence;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

/** The row count of every table in a store's database, read on a separate connection: equal counts mean nothing was written. */
final class TableCounts {
    private TableCounts() {}

    static Map<String, Integer> of(Path database) throws SQLException {
        var counts = new TreeMap<String, Integer>();
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = raw.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = sql.executeQuery("SELECT name FROM sqlite_master WHERE type='table'")) {
                while (rows.next()) tables.add(rows.getString(1));
            }
            for (String table : tables) {
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) { rows.next(); counts.put(table, rows.getInt(1)); }
            }
        }
        return counts;
    }
}

package com.curlbaby;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Saved requests, grouped, in a SQLite database. */
class ApiCollectionManager implements AutoCloseable {

    record Group(int id, String name, String description) {
    }

    record SavedRequest(int id, String name, ApiRequest request, String description) {
    }

    static class StorageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        StorageException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private interface Query<T> {
        T run(PreparedStatement statement) throws SQLException;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern LEGACY_HEADER = Pattern.compile("\"([^\"]*)\": \"(.*?)\"(?=, \"|}$)");

    private final Path path;
    private Connection connection;

    private final Secrets secrets;

    ApiCollectionManager(Path path) {
        this.path = path;
        this.secrets = new Secrets(path.resolveSibling(".curlbaby.key"));
    }

    // Opened on first use, so plain HTTP commands work even if the database cannot.
    private Connection connection() throws SQLException {
        if (connection != null) {
            return connection;
        }
        Connection opened = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement statement = opened.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS api_groups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT UNIQUE NOT NULL,
                        description TEXT,
                        created_at DATETIME DEFAULT CURRENT_TIMESTAMP)""");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS api_requests (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        group_id INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        method TEXT NOT NULL,
                        url TEXT NOT NULL,
                        headers TEXT,
                        body TEXT,
                        description TEXT,
                        created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
                        FOREIGN KEY (group_id) REFERENCES api_groups(id) ON DELETE CASCADE)""");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS variables (
                        environment TEXT NOT NULL,
                        name TEXT NOT NULL,
                        value TEXT NOT NULL,
                        PRIMARY KEY (environment, name))""");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS assertions (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        request_id INTEGER NOT NULL,
                        kind TEXT NOT NULL,
                        expected TEXT NOT NULL,
                        FOREIGN KEY (request_id) REFERENCES api_requests(id) ON DELETE CASCADE)""");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS captures (
                        request_id INTEGER NOT NULL,
                        variable TEXT NOT NULL,
                        source TEXT NOT NULL,
                        path TEXT NOT NULL,
                        PRIMARY KEY (request_id, variable),
                        FOREIGN KEY (request_id) REFERENCES api_requests(id) ON DELETE CASCADE)""");
            statement.execute("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
            Console.restrictToOwner(path); // saved headers may hold credentials
        } catch (SQLException | IOException e) {
            opened.close();
            throw new SQLException(e.getMessage(), e);
        }
        connection = opened;
        return opened;
    }

    private <T> T query(String sql, Query<T> query, Object... parameters) {
        try (PreparedStatement statement = connection().prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            return query.run(statement);
        } catch (SQLException e) {
            throw new StorageException("Database error: " + e.getMessage(), e);
        }
    }

    private int update(String sql, Object... parameters) {
        return query(sql, PreparedStatement::executeUpdate, parameters);
    }

    private List<Group> groups(String where, Object... parameters) {
        return query("SELECT id, name, description FROM api_groups " + where + " ORDER BY name", s -> {
            List<Group> groups = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    groups.add(new Group(rs.getInt(1), rs.getString(2), rs.getString(3)));
                }
            }
            return groups;
        }, parameters);
    }

    List<Group> allGroups() {
        return groups("");
    }

    /** Looks up a group by numeric ID, then by name. */
    Optional<Group> findGroup(String idOrName) {
        if (idOrName.matches("\\d{1,9}")) {
            Optional<Group> byId = groups("WHERE id = ?", Integer.parseInt(idOrName)).stream().findFirst();
            if (byId.isPresent()) {
                return byId;
            }
        }
        return groups("WHERE name = ?", idOrName).stream().findFirst();
    }

    Group createGroup(String name, String description) {
        if (name.isBlank()) {
            throw new IllegalArgumentException("Group name cannot be empty");
        }
        if (!groups("WHERE name = ?", name).isEmpty()) {
            throw new IllegalArgumentException("Group already exists: " + name);
        }
        update("INSERT INTO api_groups (name, description) VALUES (?, ?)", name, description);
        return groups("WHERE name = ?", name).get(0);
    }

    boolean renameGroup(int id, String newName) {
        return update("UPDATE api_groups SET name = ? WHERE id = ?", newName, id) > 0;
    }

    /** Also deletes the group's requests. */
    boolean deleteGroup(int id) {
        return update("DELETE FROM api_groups WHERE id = ?", id) > 0;
    }

    private String encodeHeaders(Map<String, String> headers) {
        Map<String, String> stored = new LinkedHashMap<>();
        headers.forEach((key, value) ->
                stored.put(key, Secrets.isSecret(key) ? secrets.encrypt(value) : value));
        try {
            return MAPPER.writeValueAsString(stored);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, String> decodeHeaders(String stored) {
        Map<String, String> headers = new LinkedHashMap<>();
        parseHeaders(stored).forEach((key, value) ->
                headers.put(key, Secrets.isSecret(key) ? secrets.decrypt(value) : value));
        return headers;
    }

    /** Returns the new request's ID. */
    int saveRequest(int groupId, String name, ApiRequest request, String description) {
        update("INSERT INTO api_requests (group_id, name, method, url, headers, body, description) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                groupId, name, request.method(), request.url(), encodeHeaders(request.headers()),
                request.body(), description);
        return query("SELECT last_insert_rowid()", s -> {
            try (ResultSet rs = s.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    void updateRequest(int id, String name, ApiRequest request, String description) {
        update("UPDATE api_requests SET name = ?, method = ?, url = ?, headers = ?, body = ?, "
                + "description = ? WHERE id = ?",
                name, request.method(), request.url(), encodeHeaders(request.headers()),
                request.body(), description, id);
    }

    void addAssertion(int requestId, Assertion assertion) {
        update("INSERT INTO assertions (request_id, kind, expected) VALUES (?, ?, ?)",
                requestId, assertion.kind(), assertion.expected());
    }

    void clearAssertions(int requestId) {
        update("DELETE FROM assertions WHERE request_id = ?", requestId);
    }

    List<Assertion> assertions(int requestId) {
        return query("SELECT kind, expected FROM assertions WHERE request_id = ? ORDER BY id", s -> {
            List<Assertion> found = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(new Assertion(rs.getString(1), rs.getString(2)));
                }
            }
            return found;
        }, requestId);
    }

    /** Replaces any capture of the same variable for this request. */
    void addCapture(int requestId, Capture capture) {
        update("INSERT OR REPLACE INTO captures (request_id, variable, source, path) VALUES (?, ?, ?, ?)",
                requestId, capture.variable(), capture.source(), capture.path());
    }

    void clearCaptures(int requestId) {
        update("DELETE FROM captures WHERE request_id = ?", requestId);
    }

    List<Capture> captures(int requestId) {
        return query("SELECT variable, source, path FROM captures WHERE request_id = ? ORDER BY rowid", s -> {
            List<Capture> found = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(new Capture(rs.getString(1), rs.getString(2), rs.getString(3)));
                }
            }
            return found;
        }, requestId);
    }

    /** Creates a group holding all the given requests, or nothing on failure. */
    Group importGroup(String name, List<PostmanFormat.Entry> entries) {
        try {
            connection().setAutoCommit(false);
            try {
                Group group = createGroup(name, "Imported");
                for (PostmanFormat.Entry entry : entries) {
                    int id = saveRequest(group.id(), entry.name(), entry.request(), entry.description());
                    entry.assertions().forEach(a -> addAssertion(id, a));
                    entry.captures().forEach(c -> addCapture(id, c));
                }
                connection().commit();
                return group;
            } catch (RuntimeException e) {
                connection().rollback();
                throw e;
            } finally {
                connection().setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new StorageException("Database error: " + e.getMessage(), e);
        }
    }

    private List<SavedRequest> requests(String where, Object... parameters) {
        String sql = "SELECT id, name, method, url, headers, body, description FROM api_requests "
                + where + " ORDER BY name";
        return query(sql, s -> {
            List<SavedRequest> requests = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    ApiRequest request = new ApiRequest(rs.getString(3), rs.getString(4),
                            decodeHeaders(rs.getString(5)), rs.getString(6));
                    requests.add(new SavedRequest(rs.getInt(1), rs.getString(2), request, rs.getString(7)));
                }
            }
            return requests;
        }, parameters);
    }

    List<SavedRequest> requestsIn(int groupId) {
        return requests("WHERE group_id = ?", groupId);
    }

    Optional<SavedRequest> findRequest(int id) {
        return requests("WHERE id = ?", id).stream().findFirst();
    }

    boolean deleteRequest(int id) {
        return update("DELETE FROM api_requests WHERE id = ?", id) > 0;
    }

    String activeEnvironment() {
        return query("SELECT value FROM settings WHERE key = 'environment'", s -> {
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? rs.getString(1) : "default";
            }
        });
    }

    void useEnvironment(String environment) {
        update("INSERT OR REPLACE INTO settings (key, value) VALUES ('environment', ?)", environment);
    }

    /** Environments that hold variables, plus the active one. */
    List<String> environments() {
        List<String> names = query("SELECT DISTINCT environment FROM variables", s -> {
            List<String> found = new ArrayList<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
            return found;
        });
        String active = activeEnvironment();
        if (!names.contains(active)) {
            names.add(active);
        }
        names.sort(null);
        return names;
    }

    Map<String, String> variables(String environment) {
        return query("SELECT name, value FROM variables WHERE environment = ? ORDER BY name", s -> {
            Map<String, String> found = new LinkedHashMap<>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    String value = rs.getString(2);
                    found.put(name, Secrets.isSecret(name) ? secrets.decrypt(value) : value);
                }
            }
            return found;
        }, environment);
    }

    void setVariable(String environment, String name, String value) {
        update("INSERT OR REPLACE INTO variables (environment, name, value) VALUES (?, ?, ?)",
                environment, name, Secrets.isSecret(name) ? secrets.encrypt(value) : value);
    }

    boolean unsetVariable(String environment, String name) {
        return update("DELETE FROM variables WHERE environment = ? AND name = ?", environment, name) > 0;
    }

    static Map<String, String> parseHeaders(String stored) {
        if (stored == null || stored.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(stored, new TypeReference<LinkedHashMap<String, String>>() {
            });
        } catch (JsonProcessingException e) {
            // Early versions wrote quotes inside values without escaping them.
            Map<String, String> headers = new LinkedHashMap<>();
            Matcher matcher = LEGACY_HEADER.matcher(stored);
            while (matcher.find()) {
                headers.put(matcher.group(1), matcher.group(2));
            }
            return headers;
        }
    }

    @Override
    public void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                System.err.println("Error closing database: " + e.getMessage());
            }
            connection = null;
        }
    }
}

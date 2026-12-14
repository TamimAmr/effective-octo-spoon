package com.apt.database;

import com.apt.session.Role;
import com.apt.session.SharingCodes;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;

@Repository
public class DocumentStore {

    public record Document(String documentId, String name, String state,
                           long revision, String createdAt, String modifiedAt) {}

    public record Access(String documentId, Role role) {}

    private final String url;

    public DocumentStore(@Value("${editor.database.path:editor.db}") String path) {
        url = "jdbc:sqlite:" + path;
    }

    private Connection connect() throws SQLException {
        Properties options = new Properties();
        options.setProperty("foreign_keys", "true");
        options.setProperty("busy_timeout", "5000");
        return DriverManager.getConnection(url, options);
    }

    @PostConstruct
    public void initialize() throws SQLException {
        try (Connection db = connect();
             var documents = db.prepareStatement("""
                     CREATE TABLE IF NOT EXISTS documents (
                         id TEXT PRIMARY KEY,
                         name TEXT NOT NULL,
                         state TEXT,
                         revision INTEGER NOT NULL DEFAULT 0,
                         created_at TEXT NOT NULL,
                         modified_at TEXT NOT NULL
                     )
                     """)) {
            documents.executeUpdate();
            // Codes are unique across both roles.
            try (var codes = db.prepareStatement("""
                    CREATE TABLE IF NOT EXISTS sharing_codes (
                        code TEXT PRIMARY KEY,
                        document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
                        role TEXT NOT NULL CHECK(role IN ('EDITOR','VIEWER')),
                        UNIQUE(document_id, role)
                    )
                    """)) {
                codes.executeUpdate();
            }
        }
    }

    public String create(String name, String state, SharingCodes codes) throws SQLException {
        String id = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            try {
                execute(db, """
                        INSERT INTO documents(id,name,state,created_at,modified_at)
                        VALUES (?,?,?,?,?)
                        """, id, name, state, now, now);
                String sql = "INSERT INTO sharing_codes(code,document_id,role) VALUES (?,?,?)";
                execute(db, sql, codes.getEditorCode(), id, Role.EDITOR.name());
                execute(db, sql, codes.getViewerCode(), id, Role.VIEWER.name());
                db.commit();
            } catch (SQLException error) {
                db.rollback();
                throw error;
            }
        }
        return id;
    }

    public Access resolve(String code) throws SQLException {
        try (Connection db = connect();
             var query = db.prepareStatement(
                     "SELECT document_id, role FROM sharing_codes WHERE code=?")) {
            query.setString(1, code);
            try (var rows = query.executeQuery()) {
                return rows.next() ? new Access(rows.getString(1),
                        Role.valueOf(rows.getString(2))) : null;
            }
        }
    }

    public SharingCodes codes(String id) throws SQLException {
        try (Connection db = connect();
             var query = db.prepareStatement(
                     "SELECT role, code FROM sharing_codes WHERE document_id=?")) {
            query.setString(1, id);
            String editor = null;
            String viewer = null;
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    if (Role.EDITOR.name().equals(rows.getString(1))) {
                        editor = rows.getString(2);
                    } else {
                        viewer = rows.getString(2);
                    }
                }
            }
            if (editor == null || viewer == null) {
                throw new IllegalArgumentException("Sharing codes unavailable");
            }
            return new SharingCodes(editor, viewer);
        }
    }

    public Document open(String id) throws SQLException {
        try (Connection db = connect();
             var query = db.prepareStatement("SELECT * FROM documents WHERE id=?")) {
            query.setString(1, id);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalArgumentException("Document no longer exists");
                }
                return new Document(id, rows.getString("name"), rows.getString("state"),
                        rows.getLong("revision"), rows.getString("created_at"),
                        rows.getString("modified_at"));
            }
        }
    }

    public void rename(String id, String name) throws SQLException {
        update("UPDATE documents SET name=?, modified_at=? WHERE id=?",
                name, Instant.now().toString(), id);
    }

    public void save(Document document, String state, boolean changed) throws SQLException {
        // A stale snapshot must never overwrite a newer operation.
        update("""
                UPDATE documents SET state=?, modified_at=?, revision=revision+?
                WHERE id=? AND revision=?
                """, state, Instant.now().toString(), changed ? 1 : 0,
                document.documentId(), document.revision());
    }

    public void delete(String id) throws SQLException {
        update("DELETE FROM documents WHERE id=?", id);
    }

    private void update(String sql, Object... values) throws SQLException {
        try (Connection db = connect()) {
            if (execute(db, sql, values) != 1) {
                throw new IllegalArgumentException("Document missing or changed. Open it again.");
            }
        }
    }

    private int execute(Connection db, String sql, Object... values) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            return statement.executeUpdate();
        }
    }
}

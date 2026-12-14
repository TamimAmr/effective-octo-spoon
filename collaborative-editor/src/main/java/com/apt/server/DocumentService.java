package com.apt.server;

import com.apt.database.DocumentStore;
import com.apt.database.DocumentStore.Document;
import com.apt.session.SessionManager;
import com.apt.session.SharingCodeService;
import com.apt.session.SharingCodes;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

@Service
public class DocumentService {

    private final DocumentStore store;
    private final SharingCodeService codes;
    private final SessionManager sessions;
    private final SimpMessagingTemplate broker;
    private final CrdtAdapter crdt;

    public DocumentService(DocumentStore store, SharingCodeService codes,
                           SessionManager sessions, SimpMessagingTemplate broker,
                           ObjectProvider<CrdtAdapter> adapter) {
        this.store = store;
        this.codes = codes;
        this.sessions = sessions;
        this.broker = broker;
        this.crdt = adapter.getIfAvailable();
    }

    private String name(JsonNode request) {
        String name = request.path("name").asText("").strip();
        if (!request.path("name").isTextual() || name.isBlank() || name.length() > 150
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Enter a document name of 1 to 150 characters");
        }
        return name;
    }

    public Map<String, Object> files(String session, JsonNode request) throws SQLException {
        String action = request.path("action").asText();
        String id = sessions.getDocument(session);
        if ("create".equals(action)) {
            if (id != null) {
                throw new IllegalArgumentException("Create from a new connection");
            }
            SharingCodes pair = codes.generateCodes();
            String created = store.create(name(request), crdt == null ? null : crdt.emptyState(), pair);
            return Map.of("action", action, "documentId", created, "codes", pair);
        }
        if ("list".equals(action) && id == null) {
            return Map.of("action", action, "documents", List.of());
        }
        if (id == null || (!"list".equals(action)
                && !id.equals(request.path("documentId").textValue()))) {
            throw new IllegalArgumentException("Join the requested document first");
        }

        synchronized (sessions.lockFor(id)) {
            if (!sessions.isJoined(session, id)) {
                throw new IllegalArgumentException("Membership expired");
            }
            if ("list".equals(action)) {
                return Map.of("action", action, "documents",
                        List.of(Map.of("documentId", id, "name", store.open(id).name())));
            }
            if ("open".equals(action) || "state".equals(action)) {
                return Map.of("action", action, "document", store.open(id));
            }
            requireEditor(session, id);
            switch (action) {
                case "codes" -> {
                    return Map.of("action", action, "documentId", id, "codes", codes.getCodes(id));
                }
                case "rename" -> store.rename(id, name(request));
                case "save" -> {
                    // Only the server's committed state may be saved.
                    Document current = store.open(id);
                    store.save(current, current.state(), false);
                }
                case "delete" -> {
                    store.delete(id);
                    sessions.revokeDocument(id);
                    broker.convertAndSend("/topic/document/" + id + "/deleted",
                            Map.of("documentId", id));
                }
                default -> throw new IllegalArgumentException("Unknown file action");
            }
            return Map.of("action", action, "documentId", id);
        }
    }

    public void requireEditor(String session, String id) {
        if (!sessions.canEdit(session, id)) {
            throw new IllegalArgumentException("Editor access required");
        }
    }

    public void apply(String session, String id, JsonNode operation) throws SQLException {
        synchronized (sessions.lockFor(id)) {
            requireEditor(session, id);
            if (crdt == null) {
                throw new IllegalArgumentException("CRDT integration unavailable");
            }
            if (!operation.isObject() || operation.isEmpty()) {
                throw new IllegalArgumentException("Invalid operation");
            }
            Document current = store.open(id);
            String state = current.state() == null ? crdt.emptyState() : current.state();
            String user = sessions.getUserId(session);
            CrdtAdapter.Result result;
            try {
                result = crdt.apply(state, operation, session, user);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Invalid operation");
            }
            if (result == null) {
                return;
            }
            if (result.state() == null || result.acceptedOperation() == null) {
                throw new IllegalStateException("Missing CRDT result");
            }
            store.save(current, result.state(), true);
            broker.convertAndSend("/topic/document/" + id + "/operation",
                    Map.of("revision", current.revision() + 1, "userId", user,
                            "operation", result.acceptedOperation()));
        }
    }
}

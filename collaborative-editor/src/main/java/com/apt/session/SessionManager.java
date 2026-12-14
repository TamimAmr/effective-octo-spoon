package com.apt.session;

import org.springframework.stereotype.Service;

import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.web.socket.messaging.SessionConnectEvent;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SessionManager {

    private record SessionInfo(
            String documentId,
            Role role,
            String userId
    ) {}

    private final Map<String, SessionInfo> sessions =
            new ConcurrentHashMap<>();

    private final Set<String> connected = ConcurrentHashMap.newKeySet();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    @EventListener
    public void connected(SessionConnectEvent event) {
        connected.add(SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders()));
    }

    // Only use IDs resolved from the database or a joined session.
    public Object lockFor(String documentId) {
        return locks.computeIfAbsent(documentId, key -> new Object());
    }

    public boolean joinDocument(String sessionId,
                                String documentId,
                                Role role,
                                String userId) {

        if (!connected.contains(sessionId)) {
            return false;
        }
        boolean joined = sessions.putIfAbsent(
                sessionId,
                new SessionInfo(documentId, role, userId)
        ) == null;
        // Disconnect may have arrived while the sharing code was being checked.
        if (!connected.contains(sessionId)) {
            sessions.remove(sessionId);
            return false;
        }
        return joined;
    }

    public String leaveDocument(String sessionId) {

        connected.remove(sessionId);
        String id = getDocument(sessionId);
        if (id == null) {
            return null;
        }
        // Keep the user identity stable until an in-flight operation finishes.
        synchronized (lockFor(id)) {
            return sessions.remove(sessionId) == null ? null : id;
        }
    }

    public String getUserId(String sessionId) {

        SessionInfo session = sessions.get(sessionId);

        return session == null ? null : session.userId();
    }

    public List<String> getUsers(String documentId) {

        return sessions.values()
                .stream()
                .filter(session ->
                        session.documentId().equals(documentId))
                .map(session ->
                        session.userId() + " - " + session.role())
                .toList();
    }

    public String getDocument(String sessionId) {
        SessionInfo session = sessions.get(sessionId);

        return session == null ? null : session.documentId();
    }

    public Role getRole(String sessionId) {
        SessionInfo session = sessions.get(sessionId);

        return session == null ? null : session.role();
    }

    public boolean isJoined(String sessionId, String documentId) {
        return documentId.equals(getDocument(sessionId));
    }

    public boolean canEdit(String sessionId, String documentId) {
        SessionInfo session = sessions.get(sessionId);

        return session != null
                && documentId.equals(session.documentId())
                && session.role() == Role.EDITOR;
    }

    public void revokeDocument(String documentId) {
        sessions.entrySet().removeIf(entry -> entry.getValue().documentId().equals(documentId));
        locks.remove(documentId);
    }
}

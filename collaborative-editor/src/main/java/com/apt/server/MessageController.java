package com.apt.server;

import com.apt.database.DocumentStore;
import com.apt.protocol.CursorMessage;
import com.apt.protocol.TestMessage;
import com.apt.session.SessionManager;
import com.apt.session.SharingCodeService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.sql.SQLException;
import java.util.Map;

@Controller
public class MessageController {

    private final SimpMessagingTemplate broker;
    private final SessionManager sessions;
    private final SharingCodeService codes;
    private final DocumentService documents;

    public MessageController(SimpMessagingTemplate broker, SessionManager sessions,
                             SharingCodeService codes, DocumentService documents) {
        this.broker = broker;
        this.sessions = sessions;
        this.codes = codes;
        this.documents = documents;
    }

    // The existing resource directory uses an uppercase S, including in the JAR.
    @GetMapping(value = "/test.html", produces = "text/html")
    @ResponseBody
    public ClassPathResource testPage() {
        return new ClassPathResource("Static/test.html");
    }

    private void broadcastUsers(String id) {
        broker.convertAndSend("/topic/document/" + id + "/users", sessions.getUsers(id));
    }

    @MessageMapping("/document/{documentId}/users")
    public void requestUsers(@DestinationVariable("documentId") String id,
                             @Header("simpSessionId") String session) {
        synchronized (sessions.lockFor(id)) {
            if (sessions.isJoined(session, id)) {
                broadcastUsers(id);
            }
        }
    }

    @EventListener
    public void handleDisconnect(SessionDisconnectEvent event) {
        String id = sessions.leaveDocument(event.getSessionId());
        if (id != null) {
            synchronized (sessions.lockFor(id)) {
                broadcastUsers(id);
            }
        }
    }

    @MessageMapping("/join")
    @SendToUser(value = "/queue/join", broadcast = false)
    public Map<String, String> joinDocument(@Header("simpSessionId") String session,
                                            @Payload JsonNode request) throws SQLException {
        String user = request.path("userId").textValue();
        if (user == null || user.isBlank() || user.length() > 80
                || user.chars().anyMatch(Character::isISOControl)) {
            return error("Enter a username of 1 to 80 characters");
        }
        String code = request.path("code").textValue();
        DocumentStore.Access access = codes.resolve(code);
        if (access == null) {
            return error("Invalid sharing code");
        }
        String id = access.documentId();
        synchronized (sessions.lockFor(id)) {
            // Deletion may have finished while this request waited for the lock.
            if (!access.equals(codes.resolve(code))) {
                return error("Invalid sharing code");
            }
            if (!sessions.joinDocument(session, id, access.role(), user.strip())) {
                return error("Already joined or disconnected. Reconnect first.");
            }
            broadcastUsers(id);
            return Map.of("status", "SUCCESS", "documentId", id, "role", access.role().name());
        }
    }

    @MessageMapping("/files")
    @SendToUser(value = "/queue/files", broadcast = false)
    public Map<String, Object> files(@Header("simpSessionId") String session,
                                     @Payload JsonNode request) throws SQLException {
        return documents.files(session, request);
    }

    @MessageMapping("/document/{documentId}/operation")
    public void operation(@DestinationVariable("documentId") String id,
                          @Header("simpSessionId") String session,
                          @Payload JsonNode operation) throws SQLException {
        documents.apply(session, id, operation);
    }

    // Temporary networking test only. Never save these messages as document state.
    @MessageMapping("/document/{documentId}/edit")
    public void broadcastEdit(@DestinationVariable("documentId") String id,
                              @Header("simpSessionId") String session,
                              @Payload JsonNode request) {
        synchronized (sessions.lockFor(id)) {
            documents.requireEditor(session, id);
            if (!request.path("text").isTextual()) {
                throw new IllegalArgumentException("Expected a text field");
            }
            TestMessage message = new TestMessage();
            message.setUserId(sessions.getUserId(session));
            message.setText(request.get("text").textValue());
            broker.convertAndSend("/topic/document/" + id + "/edit", message);
        }
    }

    @MessageMapping("/document/{documentId}/cursor")
    public void updateCursor(@DestinationVariable("documentId") String id,
                             @Header("simpSessionId") String session,
                             @Payload JsonNode request) {
        synchronized (sessions.lockFor(id)) {
            documents.requireEditor(session, id);
            JsonNode position = request.path("position");
            if (!position.isIntegralNumber() || !position.canConvertToInt() || position.intValue() < 0) {
                throw new IllegalArgumentException("Expected a nonnegative integer cursor position");
            }
            CursorMessage cursor = new CursorMessage();
            cursor.setUserId(sessions.getUserId(session));
            cursor.setPosition(position.intValue());
            broker.convertAndSend("/topic/document/" + id + "/cursor", cursor);
        }
    }

    private Map<String, String> error(String message) {
        return Map.of("status", "ERROR", "message", message);
    }

    @MessageExceptionHandler
    @SendToUser(value = "/queue/errors", broadcast = false)
    public Map<String, String> handleError(Exception exception) {
        if (exception instanceof MessageConversionException) {
            return error("Invalid JSON message");
        }
        if (exception instanceof SQLException) {
            return error("Database request failed. Check the document before retrying.");
        }
        if (exception instanceof IllegalArgumentException) {
            return error(exception.getMessage() == null ? "Invalid request" : exception.getMessage());
        }
        return error("Request failed. Check the message or reopen the document.");
    }
}

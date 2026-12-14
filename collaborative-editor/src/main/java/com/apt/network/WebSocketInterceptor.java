package com.apt.network;

import com.apt.session.SessionManager;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;

public class WebSocketInterceptor implements ChannelInterceptor {

    private final SessionManager sessionManager;

    public WebSocketInterceptor(SessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public Message<?> preSend(Message<?> message,
                              MessageChannel channel) {

        StompHeaderAccessor accessor =
                StompHeaderAccessor.wrap(message);

        StompCommand command = accessor.getCommand();

        String destination = accessor.getDestination();
        String sessionId = accessor.getSessionId();

        if (sessionId == null) {
            return null;
        }

        String id = sessionManager.getDocument(sessionId);
        if (command == StompCommand.SEND) {
            if ("/app/join".equals(destination) || "/app/files".equals(destination)) {
                return message;
            }
            return id != null && allowed("/app/document/" + id, destination)
                    ? message : null;
        }

        if (command == StompCommand.SUBSCRIBE) {
            if ("/user/queue/join".equals(destination)
                    || "/user/queue/files".equals(destination)
                    || "/user/queue/errors".equals(destination)) {
                return message;
            }
            return id != null && (allowed("/topic/document/" + id, destination)
                    || ("/topic/document/" + id + "/deleted").equals(destination))
                    ? message : null;
        }

        // Only connection management frames may bypass the destination checks.
        if (command == null || command == StompCommand.CONNECT || command == StompCommand.STOMP
                || command == StompCommand.DISCONNECT || command == StompCommand.UNSUBSCRIBE) {
            return message;
        }
        return null;
    }

    private boolean allowed(String prefix, String destination) {
        return (prefix + "/edit").equals(destination)
                || (prefix + "/cursor").equals(destination)
                || (prefix + "/users").equals(destination)
                || (prefix + "/operation").equals(destination);
    }
}

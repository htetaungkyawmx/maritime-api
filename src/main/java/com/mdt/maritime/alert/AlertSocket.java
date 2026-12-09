package com.mdt.maritime.alert;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

/** Pushes each new alert to every connected dashboard. */
@Slf4j
@Component
@RequiredArgsConstructor
class AlertSocket extends TextWebSocketHandler {

    private final JsonMapper json;
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(new ConcurrentWebSocketSessionDecorator(session, 5_000, 256 * 1024));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.removeIf(s -> s.getId().equals(session.getId()));
    }

    /** Runs only after the database commit, so a dashboard never hears about an alert it cannot fetch. */
    @TransactionalEventListener
    void push(AlertRaised event) {
        TextMessage message = new TextMessage(json.writeValueAsString(event.alert()));
        for (WebSocketSession session : sessions) {
            try {
                session.sendMessage(message);
            } catch (IOException | RuntimeException e) {
                log.warn("Dropping dashboard connection {}: {}", session.getId(), e.getMessage());
                sessions.remove(session);
            }
        }
    }
}

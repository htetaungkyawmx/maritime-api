package com.mdt.maritime.alert;

import com.mdt.maritime.config.MaritimeProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
class AlertSocketConfig implements WebSocketConfigurer {

    private final AlertSocket socket;
    private final MaritimeProperties props;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/ws/alerts").setAllowedOrigins(props.allowedOrigins().toArray(String[]::new));
    }
}

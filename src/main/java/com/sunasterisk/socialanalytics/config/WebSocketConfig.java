package com.sunasterisk.socialanalytics.config;

import com.sunasterisk.socialanalytics.websocket.SingleSubscriptionInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP over WebSocket at {@code /ws}, with SockJS so browsers behind proxies that block WebSocket fall back to
 * XHR streaming / polling or an iframe ({@code docs/03-kien-truc.md}, section 6). The broker is Spring's simple
 * in-memory broker on {@code /topic}; with several instances, each one relays the events of all to its own
 * browsers through a JMS topic ({@code DashboardEventRelay}).
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Same origin only (the default): the page that connects is the dashboard of this app. The iframe transport
        // loads the SockJS client in a page of its own: from this app's WebJar, not from an external CDN.
        registry.addEndpoint("/ws").withSockJS().setClientLibraryUrl(SOCKJS_CLIENT_URL);
    }

    /** At most one subscription per destination and connection ({@link SingleSubscriptionInterceptor}). */
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new SingleSubscriptionInterceptor());
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic");
        registry.setApplicationDestinationPrefixes("/app");
    }

    /** SockJS client served by the app (version from pom.xml, resolved by webjars-locator-lite). */
    static final String SOCKJS_CLIENT_URL = "/webjars/sockjs-client/dist/sockjs.min.js";
}

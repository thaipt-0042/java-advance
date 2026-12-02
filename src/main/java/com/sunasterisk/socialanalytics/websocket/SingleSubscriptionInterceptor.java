package com.sunasterisk.socialanalytics.websocket;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ChannelInterceptor;

/**
 * One subscription per destination and connection. The simple broker keeps a record for every SUBSCRIBE (one per
 * subscription id, even to the same destination) and copies each event to every record: a client sending 100,000
 * SUBSCRIBE frames would make the server hold, and fill at each event, 100,000 subscriptions. A SUBSCRIBE to a
 * destination the connection already holds is dropped, without an error or a log line; an UNSUBSCRIBE frees the
 * destination again.
 */
public class SingleSubscriptionInterceptor implements ChannelInterceptor {

    /** Session attribute: destination → id of the subscription that holds it. */
    private static final String SUBSCRIPTIONS = SingleSubscriptionInterceptor.class.getName() + ".subscriptions";

    @Override
    public @Nullable Message<?> preSend(Message<?> message, MessageChannel channel) {
        SimpMessageType type = SimpMessageHeaderAccessor.getMessageType(message.getHeaders());
        if (type != SimpMessageType.SUBSCRIBE && type != SimpMessageType.UNSUBSCRIBE) {
            return message;
        }
        Map<String, Object> attributes = SimpMessageHeaderAccessor.getSessionAttributes(message.getHeaders());
        String id = SimpMessageHeaderAccessor.getSubscriptionId(message.getHeaders());
        if (attributes == null || id == null) {
            return message;
        }
        // Frames of one connection can be handled on different threads: the WebSocket session's attributes are a
        // ConcurrentHashMap, and so is the map kept in them.
        @SuppressWarnings("unchecked")
        ConcurrentMap<String, String> held = (ConcurrentMap<String, String>) attributes.computeIfAbsent(SUBSCRIPTIONS,
                key -> new ConcurrentHashMap<String, String>());
        if (type == SimpMessageType.UNSUBSCRIBE) {
            held.values().remove(id);
            return message;
        }
        String destination = SimpMessageHeaderAccessor.getDestination(message.getHeaders());
        return destination == null || held.putIfAbsent(destination, id) == null ? message : null;
    }
}

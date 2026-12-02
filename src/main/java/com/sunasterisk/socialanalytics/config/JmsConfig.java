package com.sunasterisk.socialanalytics.config;

import com.sunasterisk.socialanalytics.service.StatsRefreshMessage;
import com.sunasterisk.socialanalytics.websocket.DashboardEvent;
import com.sunasterisk.socialanalytics.websocket.DashboardEventRelay;
import jakarta.jms.ConnectionFactory;
import java.util.Map;
import org.springframework.boot.jms.ConnectionFactoryUnwrapper;
import org.springframework.boot.jms.autoconfigure.DefaultJmsListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import org.springframework.jms.support.converter.JacksonJsonMessageConverter;
import org.springframework.jms.support.converter.MessageConverter;
import org.springframework.jms.support.converter.MessageType;

/**
 * JMS messages are JSON text ({@code docs/03-kien-truc.md}, section 5). The Java type travels as a short alias in
 * the {@code _type} property, mapped here, never as a class name: a message can only become one of these types,
 * any other {@code _type} is rejected.
 * Listeners use a transacted session (Spring Boot's default without a JTA transaction manager): an exception rolls
 * the message back and the broker delivers it again, then moves it to the dead letter queue
 * ({@code docker/artemis/broker.properties}).
 */
@Configuration
public class JmsConfig {

    static final String TYPE_PROPERTY = "_type";

    @Bean
    MessageConverter jmsMessageConverter() {
        JacksonJsonMessageConverter converter = new JacksonJsonMessageConverter();
        converter.setTargetType(MessageType.TEXT);
        converter.setTypeIdPropertyName(TYPE_PROPERTY);
        converter.setTypeIdMappings(Map.of(
                "stats-refresh", StatsRefreshMessage.class,
                "dashboard-stats-updated", DashboardEvent.StatsUpdated.class,
                "dashboard-job-finished", DashboardEvent.JobFinished.class));
        // No package is trusted: a _type outside the mappings fails the conversion (the message goes to the dead
        // letter queue) instead of loading the class it names. Unset, every package is trusted.
        converter.setTrustedPackages();
        return converter;
    }

    /**
     * Listeners of the dashboard events' topic: a topic, not a queue, so every instance receives every event (a
     * non-durable subscription each, one consumer). Auto acknowledge instead of a transacted session: an event that
     * could not be pushed is not delivered again.
     */
    @Bean(DashboardEventRelay.LISTENER_FACTORY)
    DefaultJmsListenerContainerFactory dashboardEventListenerFactory(DefaultJmsListenerContainerFactoryConfigurer
            configurer, ConnectionFactory connectionFactory) {
        DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
        configurer.configure(factory, ConnectionFactoryUnwrapper.unwrapCaching(connectionFactory));
        factory.setPubSubDomain(true);
        factory.setSessionTransacted(false);
        return factory;
    }
}

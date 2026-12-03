package com.sunasterisk.socialanalytics.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sunasterisk.socialanalytics.entity.RunStatus;
import com.sunasterisk.socialanalytics.support.LoginSession;
import com.sunasterisk.socialanalytics.support.TestcontainersConfiguration;
import java.lang.reflect.Type;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.RestClientXhrTransport;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.Transport;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

/**
 * STOMP over SockJS on a real server, as the dashboard does: logged-in session cookie on the handshake, masked
 * CSRF token from the page's meta tag in the CONNECT frame. Run over a real WebSocket and over XHR only (the
 * fallback when a proxy blocks WebSocket, which needs the HTTP-level CSRF check off for {@code /ws/**}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class WebSocketApiTests {

    private static final Pattern META = Pattern.compile("<meta name=\"(_csrf(?:_header)?)\" content=\"([^\"]+)\"");

    @LocalServerPort
    private int port;

    @Autowired
    private DashboardEventPublisher publisher;

    @Autowired
    private JmsTemplate jmsTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void aLoggedInPageReceivesTheEventsOverWebSocket() throws Exception {
        receivesEvents(new WebSocketTransport(new StandardWebSocketClient()));
    }

    @Test
    void andOverXhrWhenWebSocketIsBlocked() throws Exception {
        receivesEvents(new RestClientXhrTransport());
    }

    @Test
    void theServerOffersHeartbeatsOnConnect() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            CompletableFuture<StompHeaders> connected = new CompletableFuture<>();
            StompSession session = connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    csrfHeaders(user), new StompSessionHandlerAdapter() {
                        @Override
                        public void afterConnected(StompSession session, StompHeaders headers) {
                            connected.complete(headers);
                        }
                    });

            // heart-beat:20000,20000 in CONNECTED; 0,0 turns them off whatever the client asks for.
            assertThat(connected.get(5, TimeUnit.SECONDS).getHeartbeat()).containsExactly(20000, 20000);
            session.disconnect();
        }
    }

    @Test
    void connectWithoutTheCsrfTokenIsRefused() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            assertThatThrownBy(() -> connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    new StompHeaders()))
                    .isInstanceOf(ExecutionException.class);
        }
    }

    @Test
    void connectWithoutLoginIsRefused() throws Exception {
        try (LoginSession anonymous = LoginSession.anonymous(port)) {
            StompHeaders headers = new StompHeaders();
            headers.add("X-XSRF-TOKEN", "anything");
            assertThatThrownBy(() -> connect(anonymous, new WebSocketTransport(new StandardWebSocketClient()), headers))
                    .isInstanceOf(ExecutionException.class);
        }
    }

    @Test
    void subscribingToAnotherDestinationClosesTheSession() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            StompSession session = connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    csrfHeaders(user));

            session.subscribe("/topic/secret", new Collector(new LinkedBlockingQueue<>()));

            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (session.isConnected() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertThat(session.isConnected()).as("session closed by the server").isFalse();
        }
    }

    @Test
    void anEventSentByAnotherInstanceReachesTheBrowsersConnectedHere() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            StompSession session = connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    csrfHeaders(user));
            BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
            session.subscribe("/topic/metrics", new Collector(received));
            awaitFirstEvent(received);
            received.clear();

            // What DashboardEventPublisher of another instance (the one that ran the job) sends.
            jmsTemplate.convertAndSend(DashboardEventPublisher.TOPIC, new DashboardEvent.JobFinished(Instant.now(),
                    4343, RunStatus.PARTIAL, Instant.now()));

            Map<String, Object> job = received.poll(10, TimeUnit.SECONDS);
            assertThat(job).isNotNull().containsEntry("type", "JOB_FINISHED").containsEntry("runId", 4343);
            session.disconnect();
        }
    }

    @Test
    void anEventIsPushedOnceItsTransactionCommitsAndNeverStored() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            StompSession session = connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    csrfHeaders(user));
            BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
            session.subscribe("/topic/metrics", new Collector(received));
            awaitFirstEvent(received);
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);

            transaction.executeWithoutResult(status -> {
                events.publishEvent(new DashboardEvent.JobFinished(Instant.now(), 4646, RunStatus.FAILED,
                        Instant.now()));
                status.setRollbackOnly();
            });
            transaction.executeWithoutResult(status -> {
                events.publishEvent(new DashboardEvent.JobFinished(Instant.now(), 4545, RunStatus.SUCCEEDED,
                        Instant.now()));
                // Not in Spring Modulith's registry: nothing written with the change, nothing to update after it.
                assertThat(jdbcTemplate.queryForObject("select count(*) from EVENT_PUBLICATION "
                        + "where SERIALIZED_EVENT like '%4545%'", Long.class)).isZero();
            });

            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            List<Object> runIds = new ArrayList<>();
            while (!runIds.contains(4545) && System.nanoTime() < deadline) {
                Map<String, Object> event = received.poll(100, TimeUnit.MILLISECONDS);
                if (event != null) {
                    runIds.add(event.get("runId"));
                }
            }
            assertThat(runIds).contains(4545).doesNotContain(4646);
            session.disconnect();
        }
    }

    @Test
    void aSecondSubscriptionToTheSameDestinationIsDropped() throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            StompSession session = connect(user, new WebSocketTransport(new StandardWebSocketClient()),
                    csrfHeaders(user));
            BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
            session.subscribe("/topic/metrics", new Collector(received));
            session.subscribe("/topic/metrics", new Collector(received));
            awaitFirstEvent(received);
            // Let the events published while waiting arrive, then count the copies of one more.
            Thread.sleep(500);
            received.clear();

            publisher.publish(new DashboardEvent.JobFinished(Instant.now(), 4242, RunStatus.SUCCEEDED, Instant.now()));
            Thread.sleep(2000);

            assertThat(received).filteredOn(event -> Integer.valueOf(4242).equals(event.get("runId"))).hasSize(1);
            assertThat(session.isConnected()).isTrue();
            session.disconnect();
        }
    }

    /** The subscription is registered asynchronously: publish until the first event arrives. */
    private Map<String, Object> awaitFirstEvent(BlockingQueue<Map<String, Object>> received) throws Exception {
        Map<String, Object> event = null;
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (event == null && System.nanoTime() < deadline) {
            publisher.publish(new DashboardEvent.StatsUpdated(Instant.now(), LocalDate.of(2026, 11, 1),
                    LocalDate.of(2026, 11, 20)));
            event = received.poll(300, TimeUnit.MILLISECONDS);
        }
        assertThat(event).as("STATS_UPDATED received").isNotNull();
        return event;
    }

    private void receivesEvents(Transport transport) throws Exception {
        try (LoginSession user = LoginSession.login(port, LoginSession.USER, LoginSession.USER_PASSWORD)) {
            StompSession session = connect(user, transport, csrfHeaders(user));
            BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
            session.subscribe("/topic/metrics", new Collector(received));

            assertThat(awaitFirstEvent(received))
                    .containsEntry("type", "STATS_UPDATED")
                    .containsEntry("fromDate", "2026-11-01")
                    .containsEntry("toDate", "2026-11-20");

            received.clear();
            publisher.publish(new DashboardEvent.JobFinished(Instant.now(), 42, RunStatus.SUCCEEDED,
                    Instant.parse("2026-11-20T03:00:05Z")));
            Map<String, Object> job = received.poll(5, TimeUnit.SECONDS);
            assertThat(job).isNotNull().containsEntry("type", "JOB_FINISHED").containsEntry("runId", 42)
                    .containsEntry("status", "SUCCEEDED");
            session.disconnect();
        }
    }

    private StompSession connect(LoginSession login, Transport transport, StompHeaders connectHeaders)
            throws Exception {
        return connect(login, transport, connectHeaders, new StompSessionHandlerAdapter() { });
    }

    private StompSession connect(LoginSession login, Transport transport, StompHeaders connectHeaders,
            StompSessionHandlerAdapter handler) throws Exception {
        SockJsClient sockJs = new SockJsClient(List.of(transport));
        // The session cookie goes on the SockJS info and XHR requests too, not only on the WebSocket handshake.
        sockJs.setHttpHeaderNames("Cookie");
        WebSocketStompClient stomp = new WebSocketStompClient(sockJs);
        stomp.setMessageConverter(new JacksonJsonMessageConverter());
        // Every cookie, like a browser: the session, and XSRF-TOKEN, from which the handshake reads the token that
        // the masked one of the CONNECT frame is checked against.
        WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
        String cookies = login.cookieHeader();
        if (!cookies.isEmpty()) {
            handshake.add("Cookie", cookies);
        }
        return stomp.connectAsync("http://localhost:" + port + "/ws", handshake, connectHeaders, handler)
                .get(10, TimeUnit.SECONDS);
    }

    /** The CSRF header name and masked token from the meta tags of the dashboard. */
    private static StompHeaders csrfHeaders(LoginSession login) throws Exception {
        String page = login.send(login.request("/dashboard").GET().build()).body();
        Matcher meta = META.matcher(page);
        String token = null;
        String header = null;
        while (meta.find()) {
            if (meta.group(1).equals("_csrf")) {
                token = meta.group(2);
            } else {
                header = meta.group(2);
            }
        }
        assertThat(header).isEqualTo("X-XSRF-TOKEN");
        assertThat(token).isNotBlank();
        StompHeaders headers = new StompHeaders();
        headers.add(header, token);
        return headers;
    }

    private record Collector(BlockingQueue<Map<String, Object>> received) implements StompFrameHandler {

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return Map.class;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void handleFrame(StompHeaders headers, Object payload) {
            received.add((Map<String, Object>) payload);
        }
    }
}

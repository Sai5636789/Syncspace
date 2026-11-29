package com.syncspace.notifications;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Notifications against the real database: task assignment, mentions,
 * document sharing, and invitations persist and arrive live on the
 * recipient's /user/queue/notifications; mark-read / mark-all-read
 * move the unread count. A notification for another user is a 404.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    private String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@example.com";
    }

    private String register(String email, String displayName) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> register = rest.exchange("/api/v1/auth/register", HttpMethod.POST,
                new HttpEntity<>(
                        """
                        {"email":"%s","displayName":"%s","password":"password123"}"""
                                .formatted(email, displayName),
                        headers),
                Map.class);
        assertThat(register.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return (String) register.getBody().get("accessToken");
    }

    private String myUserId(String token) {
        ResponseEntity<Map> me = rest.exchange("/api/v1/auth/me", HttpMethod.GET,
                authEntity(token), Map.class);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (String) me.getBody().get("id");
    }

    private HttpEntity<String> authEntity(String token, String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(json, headers);
    }

    private HttpEntity<Void> authEntity(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }

    private String createWorkspace(String token, String name) {
        ResponseEntity<Map> created = rest.exchange("/api/v1/workspaces", HttpMethod.POST,
                authEntity(token, "{\"name\":\"%s\"}".formatted(name)), Map.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return (String) created.getBody().get("id");
    }

    private void inviteAndAccept(String ownerToken, String workspaceId,
                                 String memberEmail, String memberToken, String role) {
        ResponseEntity<Map> invitation = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/invitations", HttpMethod.POST,
                authEntity(ownerToken,
                        "{\"email\":\"%s\",\"role\":\"%s\"}".formatted(memberEmail, role)),
                Map.class);
        assertThat(invitation.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ResponseEntity<Map> accepted = rest.exchange(
                "/api/v1/workspaces/invitations/" + invitation.getBody().get("token") + "/accept",
                HttpMethod.POST, authEntity(memberToken, null), Map.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void inviteOnly(String ownerToken, String workspaceId, String email, String role) {
        ResponseEntity<Map> invitation = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/invitations", HttpMethod.POST,
                authEntity(ownerToken,
                        "{\"email\":\"%s\",\"role\":\"%s\"}".formatted(email, role)),
                Map.class);
        assertThat(invitation.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    private List<Map<String, Object>> listNotifications(String token, boolean unreadOnly) {
        ResponseEntity<List> response = rest.exchange(
                "/api/v1/notifications" + (unreadOnly ? "?unreadOnly=true" : ""),
                HttpMethod.GET, authEntity(token), List.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) (List<?>) response.getBody();
        return items;
    }

    private long unreadCount(String token) {
        ResponseEntity<Map> response = rest.exchange(
                "/api/v1/notifications/unread-count", HttpMethod.GET, authEntity(token), Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return ((Number) response.getBody().get("unreadCount")).longValue();
    }

    // -- STOMP helpers (same shape as the other integration tests) ----------

    private static class CaptureHandler extends StompSessionHandlerAdapter {
        final CompletableFuture<Boolean> connected = new CompletableFuture<>();

        @Override
        public void afterConnected(StompSession session, StompHeaders connectedHeaders) {
            connected.complete(true);
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            connected.complete(false);
        }
    }

    private static class MapFrameHandler implements StompFrameHandler {
        final LinkedBlockingQueue<Map<String, Object>> frames = new LinkedBlockingQueue<>();

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return Map.class;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void handleFrame(StompHeaders headers, Object payload) {
            frames.add((Map<String, Object>) payload);
        }
    }

    private StompSession connect(String token) throws Exception {
        CaptureHandler handler = new CaptureHandler();
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("stomp-notif-test-");
        scheduler.initialize();
        client.setTaskScheduler(scheduler);
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        StompSession session = client.connectAsync(
                        "ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers, handler)
                .get(5, TimeUnit.SECONDS);
        assertThat(handler.connected.get(5, TimeUnit.SECONDS)).isTrue();
        return session;
    }

    @Test
    void taskAssignmentMentionDocumentAndInviteNotifications() throws Exception {
        String anaEmail = uniqueEmail("notif-ana");
        String benEmail = uniqueEmail("notif-ben");
        String carolEmail = uniqueEmail("notif-carol");
        String anaToken = register(anaEmail, "Ana");
        String benToken = register(benEmail, "Ben");
        String carolToken = register(carolEmail, "Carol");
        String benId = myUserId(benToken);
        String workspaceId = createWorkspace(anaToken, "Notify WS");
        inviteAndAccept(anaToken, workspaceId, benEmail, benToken, "MEMBER");

        // Ben subscribes to his own notification queue before the triggers.
        StompSession benSession = connect(benToken);
        MapFrameHandler benQueue = new MapFrameHandler();
        benSession.subscribe("/user/queue/notifications", benQueue);
        Thread.sleep(500);

        // 1. Task assigned to Ben: persisted + live on his queue.
        ResponseEntity<Map> task = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.POST,
                authEntity(anaToken,
                        "{\"title\":\"Ship it\",\"assigneeId\":\"%s\"}".formatted(benId)),
                Map.class);
        assertThat(task.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> live = benQueue.frames.poll(5, TimeUnit.SECONDS);
        assertThat(live).isNotNull();
        assertThat(live.get("eventType")).isEqualTo("NOTIFICATION_CREATED");
        @SuppressWarnings("unchecked")
        Map<String, Object> liveNotif = (Map<String, Object>)
                ((Map<String, Object>) live.get("payload")).get("notification");
        assertThat(liveNotif.get("type")).isEqualTo("TASK_ASSIGNED");
        // 2 unread: the INVITATION from the invite step + this assignment.
        assertThat(unreadCount(benToken)).isEqualTo(2);

        // 2. @Ben mention in the general channel.
        ResponseEntity<List> channels = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/channels", HttpMethod.GET,
                authEntity(anaToken), List.class);
        @SuppressWarnings("unchecked")
        String generalId = (String) ((Map<String, Object>) channels.getBody().get(0)).get("id");
        StompSession anaSession = connect(anaToken);
        StompHeaders chatHeaders = new StompHeaders();
        chatHeaders.setDestination("/app/workspaces/" + workspaceId + "/chat");
        anaSession.send(chatHeaders, Map.of(
                "channelId", generalId,
                "clientMessageId", UUID.randomUUID().toString(),
                "body", "@Ben please review"));
        Map<String, Object> mention = benQueue.frames.poll(5, TimeUnit.SECONDS);
        assertThat(mention).isNotNull();
        assertThat(mention.get("eventType")).isEqualTo("NOTIFICATION_CREATED");
        @SuppressWarnings("unchecked")
        Map<String, Object> mentionNotif = (Map<String, Object>)
                ((Map<String, Object>) mention.get("payload")).get("notification");
        assertThat(mentionNotif.get("type")).isEqualTo("MENTION");
        assertThat(unreadCount(benToken)).isEqualTo(3);

        // 3. Ana creates a document: Ben gets DOCUMENT_SHARED.
        ResponseEntity<Map> document = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/documents", HttpMethod.POST,
                authEntity(anaToken, "{\"title\":\"Launch plan\"}"), Map.class);
        assertThat(document.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> shared = benQueue.frames.poll(5, TimeUnit.SECONDS);
        assertThat(shared).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> sharedNotif = (Map<String, Object>)
                ((Map<String, Object>) shared.get("payload")).get("notification");
        assertThat(sharedNotif.get("type")).isEqualTo("DOCUMENT_SHARED");
        assertThat(unreadCount(benToken)).isEqualTo(4);
        benSession.disconnect();
        anaSession.disconnect();

        // 4. Inviting registered Carol notifies her (without her accepting).
        inviteOnly(anaToken, workspaceId, carolEmail, "MEMBER");
        assertThat(unreadCount(carolToken)).isEqualTo(1);
        assertThat(listNotifications(carolToken, true).get(0).get("type")).isEqualTo("INVITATION");

        // 5. Mark one read, then mark all read; unread-only listing shrinks.
        List<Map<String, Object>> benItems = listNotifications(benToken, true);
        assertThat(benItems).hasSize(4);
        String firstId = (String) benItems.get(0).get("id");
        ResponseEntity<Map> read = rest.exchange(
                "/api/v1/notifications/" + firstId + "/read", HttpMethod.POST,
                authEntity(benToken, null), Map.class);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unreadCount(benToken)).isEqualTo(3);
        ResponseEntity<Map> readAll = rest.exchange(
                "/api/v1/notifications/read-all", HttpMethod.POST,
                authEntity(benToken, null), Map.class);
        assertThat(readAll.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) readAll.getBody().get("markedRead")).longValue()).isEqualTo(3);
        assertThat(unreadCount(benToken)).isZero();
        assertThat(listNotifications(benToken, true)).isEmpty();
        // History still lists everything.
        assertThat(listNotifications(benToken, false)).hasSize(4);

        // 6. Ana cannot mark Ben's notification read (404, not leaked).
        String benNotificationId = (String) listNotifications(benToken, false).get(0).get("id");
        ResponseEntity<Map> forbidden = rest.exchange(
                "/api/v1/notifications/" + benNotificationId + "/read", HttpMethod.POST,
                authEntity(anaToken, null), Map.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}

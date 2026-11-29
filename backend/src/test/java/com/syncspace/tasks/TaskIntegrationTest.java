package com.syncspace.tasks;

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
 * Tasks against the real database: create/list/update/move/delete, stale
 * version → 409, non-member 404s, VIEWER 403s, and the TASK_* broadcasts
 * on the workspace tasks topic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TaskIntegrationTest {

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

    private String createTask(String token, String workspaceId, String title) {
        ResponseEntity<Map> created = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.POST,
                authEntity(token, "{\"title\":\"%s\"}".formatted(title)), Map.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return (String) created.getBody().get("id");
    }

    // -- STOMP helpers (same shape as DocumentIntegrationTest) --------------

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
        scheduler.setThreadNamePrefix("stomp-task-test-");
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
    void taskCrudMoveBroadcastAndStaleVersion() throws Exception {
        String ownerEmail = uniqueEmail("task-owner");
        String memberEmail = uniqueEmail("task-member");
        String ownerToken = register(ownerEmail, "Owner");
        String memberToken = register(memberEmail, "Member");
        String strangerToken = register(uniqueEmail("task-stranger"), "Stranger");
        String workspaceId = createWorkspace(ownerToken, "Kanban WS");
        inviteAndAccept(ownerToken, workspaceId, memberEmail, memberToken, "MEMBER");

        // Non-member: 404 on list and create (existence not leaked).
        // The 404 body is the error envelope (an object), so the list
        // call reads it as a String — only the status is asserted here.
        ResponseEntity<String> hidden = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.GET,
                authEntity(strangerToken), String.class);
        assertThat(hidden.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<Map> hiddenCreate = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.POST,
                authEntity(strangerToken, "{\"title\":\"nope\"}"), Map.class);
        assertThat(hiddenCreate.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Create: first task in TODO appends at position 1024, version 0.
        String taskId = createTask(memberToken, workspaceId, "Ship it");
        ResponseEntity<List> listed = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.GET,
                authEntity(ownerToken), List.class);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody()).hasSize(1);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) listed.getBody().get(0);
        assertThat(first.get("title")).isEqualTo("Ship it");
        assertThat(first.get("status")).isEqualTo("TODO");
        assertThat(first.get("version")).isEqualTo(0);
        assertThat(((Number) first.get("position")).doubleValue()).isEqualTo(1024.0);

        // Blank title is a 400.
        ResponseEntity<Map> blank = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.POST,
                authEntity(ownerToken, "{\"title\":\"  \"}"), Map.class);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Move broadcasts TASK_UPDATED with the new version.
        StompSession session = connect(ownerToken);
        MapFrameHandler tasksTopic = new MapFrameHandler();
        session.subscribe("/topic/workspaces/" + workspaceId + "/tasks", tasksTopic);
        Thread.sleep(500);
        ResponseEntity<Map> moved = rest.exchange("/api/v1/tasks/" + taskId, HttpMethod.PUT,
                authEntity(memberToken,
                        "{\"version\":0,\"status\":\"IN_PROGRESS\",\"description\":\"In flight\"}"),
                Map.class);
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().get("status")).isEqualTo("IN_PROGRESS");
        assertThat(moved.getBody().get("description")).isEqualTo("In flight");
        assertThat(moved.getBody().get("version")).isEqualTo(1);
        Map<String, Object> event = tasksTopic.frames.poll(5, TimeUnit.SECONDS);
        assertThat(event).isNotNull();
        assertThat(event.get("eventType")).isEqualTo("TASK_UPDATED");
        assertThat(event.get("resourceId")).isEqualTo(taskId);
        assertThat(event.get("version")).isEqualTo(1);

        // Stale version is a 409 and changes nothing.
        ResponseEntity<Map> stale = rest.exchange("/api/v1/tasks/" + taskId, HttpMethod.PUT,
                authEntity(memberToken, "{\"version\":0,\"status\":\"COMPLETED\"}"), Map.class);
        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        ResponseEntity<List> stillThere = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.GET,
                authEntity(ownerToken), List.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> unchanged = (Map<String, Object>) stillThere.getBody().get(0);
        assertThat(unchanged.get("status")).isEqualTo("IN_PROGRESS");

        // Delete broadcasts TASK_DELETED; the board is empty afterwards.
        ResponseEntity<Void> deleted = rest.exchange(
                "/api/v1/tasks/" + taskId, HttpMethod.DELETE, authEntity(ownerToken), Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        Map<String, Object> deletedEvent = tasksTopic.frames.poll(5, TimeUnit.SECONDS);
        assertThat(deletedEvent).isNotNull();
        assertThat(deletedEvent.get("eventType")).isEqualTo("TASK_DELETED");
        assertThat(deletedEvent.get("resourceId")).isEqualTo(taskId);
        session.disconnect();
        ResponseEntity<List> empty = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.GET,
                authEntity(ownerToken), List.class);
        assertThat(empty.getBody()).isEmpty();
    }

    @Test
    void viewerCannotCreateOrUpdateTasks() {
        String ownerEmail = uniqueEmail("task-v-owner");
        String viewerEmail = uniqueEmail("task-v-viewer");
        String ownerToken = register(ownerEmail, "Owner");
        String viewerToken = register(viewerEmail, "Viewer");
        String workspaceId = createWorkspace(ownerToken, "Viewer WS");
        inviteAndAccept(ownerToken, workspaceId, viewerEmail, viewerToken, "VIEWER");

        ResponseEntity<Map> create = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/tasks", HttpMethod.POST,
                authEntity(viewerToken, "{\"title\":\"nope\"}"), Map.class);
        assertThat(create.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        String taskId = createTask(ownerToken, workspaceId, "Owners only");
        ResponseEntity<Map> update = rest.exchange("/api/v1/tasks/" + taskId, HttpMethod.PUT,
                authEntity(viewerToken, "{\"version\":0,\"title\":\"hijack\"}"), Map.class);
        assertThat(update.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}

package com.syncspace.dashboard;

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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Dashboard metrics against the real database: counts reflect the
 * persisted workspace state (members, documents, tasks by status,
 * activity feed); non-members get 404.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DashboardIntegrationTest {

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

    @Test
    void dashboardReflectsPersistedState() {
        String ownerEmail = uniqueEmail("dash-owner");
        String memberEmail = uniqueEmail("dash-member");
        String ownerToken = register(ownerEmail, "Owner");
        String memberToken = register(memberEmail, "Member");
        String strangerToken = register(uniqueEmail("dash-stranger"), "Stranger");
        String workspaceId = createWorkspace(ownerToken, "Metrics WS");
        inviteAndAccept(ownerToken, workspaceId, memberEmail, memberToken, "MEMBER");

        // Two documents (both active: just created).
        for (String title : List.of("Plan", "Notes")) {
            ResponseEntity<Map> document = rest.exchange(
                    "/api/v1/workspaces/" + workspaceId + "/documents", HttpMethod.POST,
                    authEntity(ownerToken, "{\"title\":\"%s\"}".formatted(title)), Map.class);
            assertThat(document.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        }

        // Three tasks: one stays TODO, one moves to IN_PROGRESS, one to COMPLETED.
        String todoId = createTask(ownerToken, workspaceId, "Todo one");
        String doingId = createTask(ownerToken, workspaceId, "Doing one");
        String doneId = createTask(ownerToken, workspaceId, "Done one");
        ResponseEntity<Map> moved = rest.exchange("/api/v1/tasks/" + doingId, HttpMethod.PUT,
                authEntity(ownerToken, "{\"version\":0,\"status\":\"IN_PROGRESS\"}"), Map.class);
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> completed = rest.exchange("/api/v1/tasks/" + doneId, HttpMethod.PUT,
                authEntity(ownerToken, "{\"version\":0,\"status\":\"COMPLETED\"}"), Map.class);
        assertThat(completed.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> dashboard = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/dashboard", HttpMethod.GET,
                authEntity(memberToken), Map.class);
        assertThat(dashboard.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = dashboard.getBody();
        assertThat(body.get("workspaceId")).isEqualTo(workspaceId);
        assertThat(body.get("memberCount")).isEqualTo(2);
        // Nobody heartbeated, so nobody is online.
        assertThat(body.get("onlineCount")).isEqualTo(0);
        assertThat(body.get("documentCount")).isEqualTo(2);
        assertThat(body.get("activeDocumentCount")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> byStatus = (Map<String, Object>) body.get("tasksByStatus");
        assertThat(byStatus.get("TODO")).isEqualTo(1);
        assertThat(byStatus.get("IN_PROGRESS")).isEqualTo(1);
        assertThat(byStatus.get("IN_REVIEW")).isEqualTo(0);
        assertThat(byStatus.get("COMPLETED")).isEqualTo(1);
        assertThat(body.get("completedTasks")).isEqualTo(1);
        assertThat(body.get("pendingTasks")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> activity = (List<Map<String, Object>>) body.get("recentActivity");
        // 3 creates + 2 moves = 5 activity rows, newest first.
        assertThat(activity).hasSize(5);
        assertThat(activity.get(0).get("action")).isIn("MOVED", "UPDATED");
        assertThat(activity.stream().map(entry -> entry.get("taskTitle")).toList())
                .containsExactlyInAnyOrder("Todo one", "Doing one", "Done one", "Doing one", "Done one");

        // Non-member: 404.
        ResponseEntity<Map> hidden = rest.exchange(
                "/api/v1/workspaces/" + workspaceId + "/dashboard", HttpMethod.GET,
                authEntity(strangerToken), Map.class);
        assertThat(hidden.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}

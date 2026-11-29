package com.syncspace.dashboard;

import com.syncspace.common.NotFoundException;
import com.syncspace.documents.DocumentRepository;
import com.syncspace.presence.PresenceService;
import com.syncspace.tasks.TaskActivity;
import com.syncspace.tasks.TaskRepository;
import com.syncspace.tasks.TaskStatus;
import com.syncspace.workspace.WorkspaceMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    @Mock
    private WorkspaceMemberRepository members;

    @Mock
    private PresenceService presence;

    @Mock
    private DocumentRepository documents;

    @Mock
    private TaskRepository tasks;

    private DashboardService service;
    private UUID userId;
    private UUID workspaceId;

    @BeforeEach
    void setUp() {
        service = new DashboardService(members, presence, documents, tasks);
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
    }

    @Test
    void dashboardCountsComeFromPersistedData() {
        when(members.existsByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(true);
        when(members.countByWorkspaceId(workspaceId)).thenReturn(3L);
        when(presence.listPresence(userId, workspaceId)).thenReturn(List.of(
                presenceMember("online"), presenceMember("online"), presenceMember("offline")));
        when(documents.countByWorkspaceId(workspaceId)).thenReturn(5L);
        when(documents.countByWorkspaceIdAndUpdatedAtAfter(eq(workspaceId), any(Instant.class)))
                .thenReturn(2L);
        when(tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.TODO)).thenReturn(1L);
        when(tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.IN_PROGRESS)).thenReturn(2L);
        when(tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.IN_REVIEW)).thenReturn(0L);
        when(tasks.countByWorkspaceIdAndStatus(workspaceId, TaskStatus.COMPLETED)).thenReturn(4L);
        when(tasks.recentActivity(eq(workspaceId), any(Pageable.class))).thenReturn(List.of());

        DashboardService.DashboardDto dto = service.getDashboard(userId, workspaceId);

        assertThat(dto.memberCount()).isEqualTo(3);
        assertThat(dto.onlineCount()).isEqualTo(2);
        assertThat(dto.documentCount()).isEqualTo(5);
        assertThat(dto.activeDocumentCount()).isEqualTo(2);
        assertThat(dto.tasksByStatus()).isEqualTo(Map.of(
                TaskStatus.TODO, 1L, TaskStatus.IN_PROGRESS, 2L,
                TaskStatus.IN_REVIEW, 0L, TaskStatus.COMPLETED, 4L));
        assertThat(dto.completedTasks()).isEqualTo(4);
        assertThat(dto.pendingTasks()).isEqualTo(3);
        assertThat(dto.recentActivity()).isEmpty();
    }

    @Test
    void nonMemberGets404() {
        when(members.existsByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(false);
        assertThatThrownBy(() -> service.getDashboard(userId, workspaceId))
                .isInstanceOf(NotFoundException.class);
    }

    private PresenceService.PresenceMemberDto presenceMember(String status) {
        return new PresenceService.PresenceMemberDto(
                UUID.randomUUID(), "a@example.com", "Ana",
                com.syncspace.workspace.WorkspaceRole.MEMBER, Instant.now(),
                status, Instant.now());
    }
}

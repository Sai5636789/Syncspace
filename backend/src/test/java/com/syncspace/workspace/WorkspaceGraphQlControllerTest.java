package com.syncspace.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.syncspace.common.NotFoundException;
import com.syncspace.workspace.WorkspaceGraphQlController.MemberView;
import com.syncspace.workspace.WorkspaceGraphQlController.WorkspaceView;
import com.syncspace.workspace.WorkspaceService.MemberDto;
import com.syncspace.workspace.WorkspaceService.WorkspaceDto;

import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;

class WorkspaceGraphQlControllerTest {

    private final WorkspaceService service = mock(WorkspaceService.class);
    private final WorkspaceGraphQlController controller = new WorkspaceGraphQlController(service);
    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-22T00:00:00Z");

    private WorkspaceDto dto() {
        return new WorkspaceDto(workspaceId, "Team", "desc", userId, WorkspaceRole.OWNER, now, now);
    }

    @Test
    void myWorkspacesDelegatesToServiceWithCallerId() {
        when(service.listMine(userId)).thenReturn(List.of(dto()));

        List<WorkspaceView> result = controller.myWorkspaces(userId);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).id()).isEqualTo(workspaceId);
        assertThat(result.get(0).role()).isEqualTo(WorkspaceRole.OWNER);
        assertThat(result.get(0).createdAt()).isEqualTo("2026-12-22T00:00:00Z");
        verify(service).listMine(userId);
    }

    @Test
    void workspacePropagatesNotFoundForNonMembers() {
        when(service.get(userId, workspaceId)).thenThrow(new NotFoundException("workspace not found"));

        assertThatThrownBy(() -> controller.workspace(userId, workspaceId))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void workspaceMembersMapsMemberDtos() {
        when(service.listMembers(userId, workspaceId)).thenReturn(List.of(
                new MemberDto(userId, "a@example.com", "A", WorkspaceRole.ADMIN, now)));

        List<MemberView> result = controller.workspaceMembers(userId, workspaceId);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).email()).isEqualTo("a@example.com");
        assertThat(result.get(0).joinedAt()).isEqualTo("2026-12-22T00:00:00Z");
    }

    @Test
    void schemaFileParsesAndDeclaresTheQuerySurface() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/graphql/schema.graphqls")) {
            assertThat(in).isNotNull();
            String sdl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            TypeDefinitionRegistry registry = new SchemaParser().parse(sdl);
            assertThat(registry.getType("Query")).isPresent();
            assertThat(registry.getType("Workspace")).isPresent();
            assertThat(registry.getType("WorkspaceMember")).isPresent();
            assertThat(registry.getType("WorkspaceRole")).isPresent();
        }
    }
}

package com.syncspace.workspace;

import java.util.List;
import java.util.UUID;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.syncspace.workspace.WorkspaceService.MemberDto;
import com.syncspace.workspace.WorkspaceService.WorkspaceDto;

/**
 * GraphQL read API for workspaces (schema:
 * {@code resources/graphql/schema.graphqls}). Thin resolver layer over
 * {@link WorkspaceService} — the same service, membership checks, and
 * not-found semantics as the REST {@link WorkspaceController}. No business
 * rules live here; mutations remain REST-only.
 */
@Controller
public class WorkspaceGraphQlController {

    private final WorkspaceService workspaceService;

    public WorkspaceGraphQlController(WorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @QueryMapping
    public List<WorkspaceView> myWorkspaces(@AuthenticationPrincipal UUID userId) {
        return workspaceService.listMine(userId).stream().map(WorkspaceView::from).toList();
    }

    @QueryMapping
    public WorkspaceView workspace(@AuthenticationPrincipal UUID userId, @Argument UUID id) {
        return WorkspaceView.from(workspaceService.get(userId, id));
    }

    @QueryMapping
    public List<MemberView> workspaceMembers(@AuthenticationPrincipal UUID userId,
                                             @Argument UUID workspaceId) {
        return workspaceService.listMembers(userId, workspaceId).stream().map(MemberView::from).toList();
    }

    /** Schema-shaped view; timestamps rendered as ISO-8601 strings. */
    public record WorkspaceView(UUID id, String name, String description, UUID ownerId,
                                WorkspaceRole role, String createdAt, String updatedAt) {
        static WorkspaceView from(WorkspaceDto dto) {
            return new WorkspaceView(dto.id(), dto.name(), dto.description(), dto.ownerId(),
                    dto.role(), dto.createdAt().toString(), dto.updatedAt().toString());
        }
    }

    public record MemberView(UUID userId, String email, String displayName,
                             WorkspaceRole role, String joinedAt) {
        static MemberView from(MemberDto dto) {
            return new MemberView(dto.userId(), dto.email(), dto.displayName(),
                    dto.role(), dto.joinedAt().toString());
        }
    }
}

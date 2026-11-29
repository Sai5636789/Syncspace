package com.syncspace.dashboard;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Real dashboard metrics for one workspace. Membership is enforced in
 * {@link DashboardService}; non-members get 404.
 */
@RestController
@RequestMapping("/api/v1")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/workspaces/{workspaceId}/dashboard")
    public DashboardService.DashboardDto getDashboard(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID workspaceId) {
        return dashboardService.getDashboard(userId, workspaceId);
    }
}

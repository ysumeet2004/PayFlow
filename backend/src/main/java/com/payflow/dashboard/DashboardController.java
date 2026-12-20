package com.payflow.dashboard;

import com.payflow.dashboard.DashboardService.SelfDashboard;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@PreAuthorize("isAuthenticated()")
public class DashboardController {

    private final DashboardService dashboards;

    public DashboardController(DashboardService dashboards) {
        this.dashboards = dashboards;
    }

    @GetMapping("/me/dashboard")
    public ApiResponse<SelfDashboard> self() {
        return ApiResponse.ok(dashboards.self(CurrentUser.companyId(), CurrentUser.userId(), CurrentUser.get().employeeId()));
    }

    @GetMapping("/dashboard")
    public ApiResponse<Map<String, Object>> company() {
        return ApiResponse.ok(dashboards.company(CurrentUser.get()));
    }
}

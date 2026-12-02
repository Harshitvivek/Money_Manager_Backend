package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.user;
import static com.moneymanager.group.controller.GroupRequests.page;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.service.GroupWorkspaceService;
import com.moneymanager.group.service.GroupWorkspaceService.Activity;
import com.moneymanager.group.service.GroupWorkspaceService.MyBalance;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.repository.GroupWorkspaceReader.Decision;
import com.moneymanager.group.repository.GroupWorkspaceReader.PositionEvent;
import java.time.Instant;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/groups/{groupId}")
public class GroupWorkspaceController {
    private final GroupWorkspaceService workspace;

    public GroupWorkspaceController(GroupWorkspaceService workspace) {
        this.workspace = workspace;
    }

    @GetMapping("/financial-activity")
    public ApiResponse<Activity> activity(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestParam(required = false) Instant beforeTime, @RequestParam(required = false) Integer beforeSource,
            @RequestParam(required = false) Long beforeId, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(workspace.activity(user(userId), groupId, beforeTime, beforeSource, beforeId, size));
    }

    @GetMapping("/balances/mine")
    public ApiResponse<MyBalance> myBalance(@AuthenticationPrincipal Long userId, @PathVariable Long groupId) {
        return ApiResponse.success(workspace.myBalance(user(userId), groupId));
    }

    @GetMapping("/positions/{positionId}/activity")
    public ApiResponse<PageResponse<PositionEvent>> positionActivity(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long positionId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(workspace.positionActivity(user(userId), groupId, positionId, page(page, size)));
    }

    @GetMapping("/payment-decisions")
    public ApiResponse<PageResponse<Decision>> decisions(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(workspace.decisions(user(userId), groupId, page(page, size)));
    }
}

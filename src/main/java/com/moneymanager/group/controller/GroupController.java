package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.page;
import static com.moneymanager.group.controller.GroupRequests.user;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.dto.GroupDtos.ActivityResponse;
import com.moneymanager.group.dto.GroupDtos.CategoryChange;
import com.moneymanager.group.dto.GroupDtos.CategoryResponse;
import com.moneymanager.group.dto.GroupDtos.GroupResponse;
import com.moneymanager.group.dto.GroupDtos.MembershipChange;
import com.moneymanager.group.dto.GroupDtos.MembershipResponse;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.service.GroupService;
import com.moneymanager.group.service.GroupWorkspaceService;
import com.moneymanager.group.service.GroupWorkspaceService.OverviewItem;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/groups")
public class GroupController {
    private final GroupService groups;
    private final GroupWorkspaceService workspace;

    public GroupController(GroupService groups, GroupWorkspaceService workspace) {
        this.groups = groups;
        this.workspace = workspace;
    }

    @GetMapping
    public ApiResponse<PageResponse<GroupResponse>> list(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(groups.list(user(userId), page(page, size)));
    }

    @GetMapping("/overview")
    public ApiResponse<PageResponse<OverviewItem>> overview(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(workspace.overview(user(userId), page(page, size)));
    }

    /** {@code Idempotency-Key} is required; a same-key retry replays the stored {@code 201} response. */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> create(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) JsonNode body) {
        return GroupRequests.stored(groups.create(user(userId), key, body));
    }

    @GetMapping("/{groupId}")
    public ApiResponse<GroupResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long groupId) {
        return ApiResponse.success(groups.get(user(userId), groupId));
    }

    @PatchMapping("/{groupId}")
    public ApiResponse<GroupResponse> update(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.update(user(userId), groupId, body));
    }

    @PostMapping("/{groupId}/archive")
    public ApiResponse<GroupResponse> archive(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.archive(user(userId), groupId, body));
    }

    @PostMapping("/{groupId}/restore")
    public ApiResponse<GroupResponse> restore(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.restore(user(userId), groupId, body));
    }

    @GetMapping("/{groupId}/members")
    public ApiResponse<PageResponse<MembershipResponse>> members(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(groups.members(user(userId), groupId, status, search, page(page, size)));
    }

    @PostMapping("/{groupId}/members/{membershipId}/role")
    public ApiResponse<MembershipChange> changeRole(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long membershipId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.changeRole(user(userId), groupId, membershipId, body));
    }

    @PostMapping("/{groupId}/members/{membershipId}/remove")
    public ApiResponse<MembershipChange> remove(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long membershipId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.remove(user(userId), groupId, membershipId, body));
    }

    @PostMapping("/{groupId}/transfer-owner")
    public ApiResponse<MembershipChange> transferOwner(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.transferOwner(user(userId), groupId, body));
    }

    @PostMapping("/{groupId}/leave")
    public ApiResponse<MembershipChange> leave(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.leave(user(userId), groupId, body));
    }

    @GetMapping("/{groupId}/activity")
    public ApiResponse<PageResponse<ActivityResponse>> activity(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.success(groups.activity(user(userId), groupId, page(page, size)));
    }

    @GetMapping("/{groupId}/categories")
    public ApiResponse<PageResponse<CategoryResponse>> categories(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(groups.categories(user(userId), groupId, status, search, page(page, size)));
    }

    @PostMapping("/{groupId}/categories")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CategoryChange> createCategory(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.createCategory(user(userId), groupId, body));
    }

    @PatchMapping("/{groupId}/categories/{categoryId}")
    public ApiResponse<CategoryChange> updateCategory(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @PathVariable Long categoryId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(groups.updateCategory(user(userId), groupId, categoryId, body));
    }
}

package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.page;
import static com.moneymanager.group.controller.GroupRequests.user;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.dto.GroupDtos.CreatedInviteLink;
import com.moneymanager.group.dto.GroupDtos.InvitationChange;
import com.moneymanager.group.dto.GroupDtos.InvitationResponse;
import com.moneymanager.group.dto.GroupDtos.InviteLinkChange;
import com.moneymanager.group.dto.GroupDtos.InviteLinkPreview;
import com.moneymanager.group.dto.GroupDtos.InviteLinkResponse;
import com.moneymanager.group.dto.GroupDtos.JoinResponse;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.service.GroupInvitationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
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
@RequestMapping("/api/v1")
public class GroupInvitationController {
    private final GroupInvitationService invitations;

    public GroupInvitationController(GroupInvitationService invitations) {
        this.invitations = invitations;
    }

    @GetMapping("/groups/{groupId}/invitations")
    public ApiResponse<PageResponse<InvitationResponse>> groupInvitations(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.success(invitations.groupInvitations(user(userId), groupId, page(page, size)));
    }

    /** {@code Idempotency-Key} is required; a same-key retry replays the stored {@code 201} response. */
    @PostMapping(value = "/groups/{groupId}/invitations", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> invite(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @PathVariable Long groupId,
            @RequestBody(required = false) JsonNode body) {
        return GroupRequests.stored(invitations.invite(user(userId), key, groupId, body));
    }

    @PostMapping("/groups/{groupId}/invitations/{invitationId}/revoke")
    public ApiResponse<InvitationChange> revoke(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long invitationId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.revoke(user(userId), groupId, invitationId, body));
    }

    @GetMapping("/group-invitations")
    public ApiResponse<PageResponse<InvitationResponse>> inbox(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(invitations.inbox(user(userId), page(page, size)));
    }

    @PostMapping("/group-invitations/{invitationId}/accept")
    public ApiResponse<JoinResponse> accept(@AuthenticationPrincipal Long userId, @PathVariable Long invitationId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.accept(user(userId), invitationId, body));
    }

    @PostMapping("/group-invitations/{invitationId}/decline")
    public ApiResponse<InvitationResponse> decline(@AuthenticationPrincipal Long userId,
            @PathVariable Long invitationId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.decline(user(userId), invitationId, body));
    }

    @GetMapping("/groups/{groupId}/invite-links")
    public ApiResponse<PageResponse<InviteLinkResponse>> links(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ApiResponse.success(invitations.listLinks(user(userId), groupId, page(page, size)));
    }

    /** The response is the only time the link code is ever returned. */
    @PostMapping("/groups/{groupId}/invite-links")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CreatedInviteLink> createLink(@AuthenticationPrincipal Long userId,
            @PathVariable Long groupId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.createLink(user(userId), groupId, body));
    }

    @PostMapping("/groups/{groupId}/invite-links/{linkId}/revoke")
    public ApiResponse<InviteLinkChange> revokeLink(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long linkId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.revokeLink(user(userId), groupId, linkId, body));
    }

    @PostMapping("/groups/{groupId}/invite-links/{linkId}/rotate")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<CreatedInviteLink> rotateLink(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @PathVariable Long linkId, @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.rotateLink(user(userId), groupId, linkId, body));
    }

    @PostMapping("/group-invite-links/preview")
    public ApiResponse<InviteLinkPreview> preview(@AuthenticationPrincipal Long userId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.preview(user(userId), body));
    }

    @PostMapping("/group-invite-links/accept")
    public ApiResponse<JoinResponse> acceptLink(@AuthenticationPrincipal Long userId,
            @RequestBody(required = false) JsonNode body) {
        return ApiResponse.success(invitations.acceptLink(user(userId), body));
    }
}

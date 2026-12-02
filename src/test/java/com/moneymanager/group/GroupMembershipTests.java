package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.group.dto.GroupDtos.JoinResponse;
import com.moneymanager.group.service.GroupInvitationService;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.groups.lookup-max-requests=200", "app.groups.invite-link-max-requests=200"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupMembershipTests {
    static final String GROUPS = "/api/v1/groups";
    static final String INBOX = "/api/v1/group-invitations";
    static final String LINKS = "/api/v1/group-invite-links";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private GroupInvitationService invitationService;
    private int phone = 0;
    private Actor alice;
    private Actor bob;
    private Actor carol;
    private Actor dave;

    record Actor(User user, String bearer) {}

    @BeforeEach
    void setUp() throws Exception {
        GroupIdentityTestSupport.clean(jdbc);
        alice = actor("alice");
        bob = actor("bob");
        carol = actor("carol");
        dave = actor("dave");
    }

    @AfterEach
    void cleanUp() {
        GroupIdentityTestSupport.clean(jdbc);
    }

    // ---------------------------------------------------------------- groups

    @Test
    void createIsIdempotentValidatedAndMakesTheCallerOwner() throws Exception {
        Map<String, Object> trip = Map.of("name", "Goa trip", "type", "SHARED_EXPENSES", "currency", "INR");
        JsonNode created = data(send(post(GROUPS), alice, "create-1", trip).andExpect(status().isCreated()));
        assertThat(created.path("type").stringValue()).isEqualTo("SHARED_EXPENSES");
        assertThat(created.path("currency").stringValue()).isEqualTo("INR");
        assertThat(created.path("status").stringValue()).isEqualTo("ACTIVE");
        assertThat(created.path("revision").longValue()).isZero();
        assertThat(created.path("myMembership").path("role").stringValue()).isEqualTo("OWNER");
        assertThat(created.path("myMembership").path("username").stringValue()).isEqualTo("alice");
        assertThat(created.path("myMembership").has("userId")).isFalse();

        send(post(GROUPS), alice, "create-1", trip).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(created.path("id").longValue()));
        send(post(GROUPS), alice, "create-1", Map.of("name", "Other", "type", "SHARED_EXPENSES", "currency", "INR"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        assertThat(count("expense_groups")).isEqualTo(1);
        assertThat(count("group_memberships")).isEqualTo(1);

        send(post(GROUPS), alice, null, trip).andExpect(status().isBadRequest());
        send(post(GROUPS), alice, "create-2", Map.of("name", "X", "type", "PERSONAL", "currency", "INR"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_GROUP_TYPE"));
        send(post(GROUPS), alice, "create-3", Map.of("name", "X", "type", "BUSINESS_EXPENSES", "currency", "USD"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CURRENCY"));
        send(post(GROUPS), alice, "create-4", Map.of("name", "X", "type", "BUSINESS_EXPENSES", "currency", "INR",
                "ownerUserId", 1)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        // Type and currency are immutable: PATCH accepts only name/description.
        send(patch(GROUPS + "/" + created.path("id").longValue()), alice, null,
                Map.of("expectedRevision", 0, "type", "BUSINESS_EXPENSES")).andExpect(status().isBadRequest());

        Actor inactive = inactiveActor();
        send(post(GROUPS), inactive, "create-5", trip).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_REQUIRED"));
        mvc.perform(get(GROUPS).header("Authorization", inactive.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS)).andExpect(status().isUnauthorized());
    }

    @Test
    void updatesUseExpectedRevisionAndListsArePaginated() throws Exception {
        long id = createGroup(alice, "Flat");
        createGroup(alice, "Office");
        send(patch(GROUPS + "/" + id), alice, null, Map.of("expectedRevision", 0, "name", "Flat 4B"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Flat 4B"))
                .andExpect(jsonPath("$.data.revision").value(1));
        send(patch(GROUPS + "/" + id), alice, null, Map.of("expectedRevision", 0, "name", "Stale"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        mvc.perform(get(GROUPS).param("size", "1").header("Authorization", alice.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.totalElements").value(2)).andExpect(jsonPath("$.data.totalPages").value(2));
        mvc.perform(get(GROUPS).param("size", "101").header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- targeted invitations

    @Test
    void targetedInvitationRequiresRecipientConsentAndIsPrivate() throws Exception {
        long groupId = createGroup(alice, "Trip");
        JsonNode invitation = data(invite(alice, "inv-1", groupId, "USERNAME", "BOB").andExpect(status().isCreated()))
                .path("invitation");
        long invitationId = invitation.path("id").longValue();
        assertThat(invitation.path("status").stringValue()).isEqualTo("PENDING");
        assertThat(invitation.path("target").path("username").stringValue()).isEqualTo("bob");
        assertThat(invitation.toString()).doesNotContain("mobile").doesNotContain("userId");
        // Same key replays; a different key for the same person is a duplicate pending invitation.
        send(post(GROUPS + "/" + groupId + "/invitations"), alice, "inv-1", Map.of("expectedGroupRevision", 0,
                "target", Map.of("kind", "USERNAME", "value", "BOB"))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.invitation.id").value(invitationId));
        invite(alice, "inv-2", groupId, "USERNAME", "bob").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INVITATION_ALREADY_PENDING"));
        invite(alice, "inv-3", groupId, "USERNAME", "nobody_here").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("GROUP_USER_NOT_FOUND"));
        assertThat(count("group_memberships")).isEqualTo(1);

        // Before joining the recipient sees the invitation, but no group data; others see nothing.
        mvc.perform(get(INBOX).header("Authorization", bob.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(invitationId))
                .andExpect(jsonPath("$.data.items[0].groupName").value("Trip"));
        mvc.perform(get(INBOX).header("Authorization", carol.bearer()))
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));
        mvc.perform(get(GROUPS + "/" + groupId + "/activity").header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound());
        send(post(INBOX + "/" + invitationId + "/accept"), carol, null, Map.of("expectedRevision", 0))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_INVITATION_NOT_FOUND"));

        send(post(INBOX + "/" + invitationId + "/accept"), bob, null, Map.of("expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.joined").value(true))
                .andExpect(jsonPath("$.data.group.myMembership.role").value("MEMBER"));
        send(post(INBOX + "/" + invitationId + "/accept"), bob, null, Map.of("expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.joined").value(false));
        send(post(INBOX + "/" + invitationId + "/decline"), bob, null, Map.of("expectedRevision", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INVITATION_ALREADY_USED"));
        assertThat(count("group_memberships")).isEqualTo(2);
        invite(alice, "inv-4", groupId, "USERNAME", "bob").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("MEMBER_ALREADY_ACTIVE"));

        // Ordinary members cannot invite or see invitations.
        invite(bob, "inv-5", groupId, "USERNAME", "carol").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/invitations").header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].userId").doesNotExist());
    }

    @Test
    void declineRevokeAndExpiryAreTerminalAndExpiredInvitationsCanBeReplaced() throws Exception {
        long groupId = createGroup(alice, "Trip");
        long carolInvite = data(invite(alice, "c-1", groupId, "USER_CODE", userCode(carol))
                .andExpect(status().isCreated())).path("invitation").path("id").longValue();
        send(post(INBOX + "/" + carolInvite + "/decline"), carol, null, Map.of("expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DECLINED"));
        send(post(INBOX + "/" + carolInvite + "/decline"), carol, null, Map.of("expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DECLINED"));
        send(post(INBOX + "/" + carolInvite + "/accept"), carol, null, Map.of("expectedRevision", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INVITATION_ALREADY_USED"));

        long daveInvite = data(invite(alice, "d-1", groupId, "GROUP_USER_REF", groupUserRef(dave))
                .andExpect(status().isCreated())).path("invitation").path("id").longValue();
        send(post(GROUPS + "/" + groupId + "/invitations/" + daveInvite + "/revoke"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.invitation.status").value("REVOKED"));
        send(post(INBOX + "/" + daveInvite + "/accept"), dave, null, Map.of("expectedRevision", 1))
                .andExpect(status().isGone()).andExpect(jsonPath("$.errorCode").value("INVITATION_REVOKED"));

        long bobInvite = data(invite(alice, "b-1", groupId, "USERNAME", "bob").andExpect(status().isCreated()))
                .path("invitation").path("id").longValue();
        expire("group_invitations", bobInvite);
        mvc.perform(get(INBOX).header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.items[0].status").value("EXPIRED"));
        send(post(INBOX + "/" + bobInvite + "/accept"), bob, null, Map.of("expectedRevision", 0))
                .andExpect(status().isGone()).andExpect(jsonPath("$.errorCode").value("INVITATION_EXPIRED"));
        long replacement = data(invite(alice, "b-2", groupId, "USERNAME", "bob").andExpect(status().isCreated()))
                .path("invitation").path("id").longValue();
        assertThat(replacement).isNotEqualTo(bobInvite);
        assertThat(jdbc.queryForObject("SELECT status FROM group_invitations WHERE id = ?", String.class, bobInvite))
                .isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_invitations WHERE status = 'PENDING'", Integer.class))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- invite links

    @Test
    void inviteLinkCodeIsShownOnceHashedAndRequiresExplicitAcceptance() throws Exception {
        long groupId = createGroup(alice, "Office");
        String requestId = UUID.randomUUID().toString();
        JsonNode created = data(send(post(GROUPS + "/" + groupId + "/invite-links"), alice, null,
                Map.of("expectedGroupRevision", 0, "clientRequestId", requestId)).andExpect(status().isCreated()));
        String code = created.path("code").stringValue();
        long linkId = created.path("link").path("id").longValue();
        assertThat(code).matches("G-[A-Za-z0-9_-]{43}");
        assertThat(created.path("link").path("status").stringValue()).isEqualTo("ACTIVE");
        String stored = jdbc.queryForObject("SELECT code_hash FROM group_invite_links WHERE id = ?", String.class, linkId);
        assertThat(stored).matches("[0-9a-f]{64}").doesNotContain(code.substring(2));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_write_requests WHERE response_body LIKE ?",
                Integer.class, "%" + code.substring(2) + "%")).isZero();
        mvc.perform(get(GROUPS + "/" + groupId + "/invite-links").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(linkId))
                .andExpect(jsonPath("$.data.items[0].code").doesNotExist());
        send(post(GROUPS + "/" + groupId + "/invite-links"), alice, null,
                Map.of("expectedGroupRevision", 1, "clientRequestId", requestId.toUpperCase()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INVITE_LINK_SECRET_UNAVAILABLE"));

        // Preview shows only the group name/type and the caller's own status; nothing is joined by previewing.
        JsonNode preview = data(send(post(LINKS + "/preview"), bob, null, Map.of("code", code)).andExpect(status().isOk()));
        assertThat(preview.path("groupName").stringValue()).isEqualTo("Office");
        assertThat(preview.path("myMembershipStatus").isNull()).isTrue();
        assertThat(preview.has("members")).isFalse();
        assertThat(count("group_memberships")).isEqualTo(1);
        send(post(LINKS + "/preview"), bob, null, Map.of("code", "G-" + "A".repeat(43)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_INVITATION_NOT_FOUND"));
        send(post(LINKS + "/preview"), bob, null, Map.of("code", "not-a-code")).andExpect(status().isNotFound());
        send(post(LINKS + "/accept"), inactiveActor(), null, Map.of("code", code)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_REQUIRED"));

        send(post(LINKS + "/accept"), bob, null, Map.of("code", code)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.joined").value(true))
                .andExpect(jsonPath("$.data.group.myMembership.role").value("MEMBER"));
        send(post(LINKS + "/accept"), bob, null, Map.of("code", code)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.joined").value(false));

        // Rotation revokes the old code and returns a new one exactly once.
        JsonNode rotated = data(send(post(GROUPS + "/" + groupId + "/invite-links/" + linkId + "/rotate"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0,
                        "clientRequestId", UUID.randomUUID().toString())).andExpect(status().isCreated()));
        String newCode = rotated.path("code").stringValue();
        assertThat(newCode).isNotEqualTo(code);
        send(post(LINKS + "/accept"), carol, null, Map.of("code", code)).andExpect(status().isGone())
                .andExpect(jsonPath("$.errorCode").value("INVITATION_REVOKED"));
        send(post(LINKS + "/accept"), carol, null, Map.of("code", newCode)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.joined").value(true));

        expire("group_invite_links", rotated.path("link").path("id").longValue());
        send(post(LINKS + "/accept"), dave, null, Map.of("code", newCode)).andExpect(status().isGone())
                .andExpect(jsonPath("$.errorCode").value("INVITATION_EXPIRED"));

        // Members cannot manage links.
        send(post(GROUPS + "/" + groupId + "/invite-links"), bob, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "clientRequestId", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get(GROUPS + "/" + groupId + "/invite-links").header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden());
    }

    @Test
    void removedMembersNeedReadmissionButVoluntaryLeaversMayRejoinWithTheSameMembership() throws Exception {
        long groupId = createGroup(alice, "Club");
        String code = createLink(alice, groupId);
        long bobMembership = join(bob, code);
        long carolMembership = join(carol, code);

        remove(alice, groupId, bobMembership).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.status").value("REMOVED"))
                .andExpect(jsonPath("$.data.membership.exitReason").value("ADMIN_DEACTIVATED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", alice.bearer())
                .param("search", "BoB").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].status").value("REMOVED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", alice.bearer())
                .param("search", "bob").param("status", "ACTIVE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", alice.bearer())
                .param("search", "_")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", dave.bearer())
                .param("search", "bob")).andExpect(status().isNotFound());
        send(post(LINKS + "/accept"), bob, null, Map.of("code", code)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("READMISSION_INVITE_REQUIRED"));

        // A former member keeps their own record but not the group's current data.
        mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", bob.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myMembership.status").value("REMOVED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get(GROUPS + "/" + groupId + "/categories").header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden());
        JsonNode activity = data(mvc.perform(get(GROUPS + "/" + groupId + "/activity")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(activity.path("items").size()).isPositive();
        activity.path("items").forEach(event ->
                assertThat(event.path("subjectMembershipId").longValue()).isEqualTo(bobMembership));
        send(post(GROUPS + "/" + groupId + "/leave"), bob, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("MEMBER_INACTIVE"));

        long invitationId = data(invite(alice, "readmit", groupId, "USERNAME", "bob").andExpect(status().isCreated()))
                .path("invitation").path("id").longValue();
        send(post(INBOX + "/" + invitationId + "/accept"), bob, null, Map.of("expectedRevision", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.joined").value(true))
                .andExpect(jsonPath("$.data.group.myMembership.id").value(bobMembership))
                .andExpect(jsonPath("$.data.group.myMembership.status").value("ACTIVE"));

        JsonNode left = data(send(post(GROUPS + "/" + groupId + "/leave"), carol, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 0))
                .andExpect(status().isOk())).path("membership");
        assertThat(left.path("status").stringValue()).isEqualTo("LEFT");
        assertThat(left.path("exitReason").stringValue()).isEqualTo("VOLUNTARY");
        JsonNode rejoined = data(send(post(LINKS + "/accept"), carol, null, Map.of("code", code))
                .andExpect(status().isOk())).path("group").path("myMembership");
        assertThat(rejoined.path("id").longValue()).isEqualTo(carolMembership);
        assertThat(rejoined.path("firstJoinedAt").stringValue()).isEqualTo(left.path("firstJoinedAt").stringValue());
        assertThat(count("group_memberships")).isEqualTo(3);
    }

    // ---------------------------------------------------------------- roles

    @Test
    void ownerManagesAdminsAndAdminsManageOnlyOrdinaryMembers() throws Exception {
        long groupId = createGroup(alice, "Business");
        String code = createLink(alice, groupId);
        long ownerId = myMembership(alice, groupId);
        long bobId = join(bob, code);
        long carolId = join(carol, code);
        long daveId = join(dave, code);

        changeRole(alice, groupId, bobId, "ADMIN").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membership.role").value("ADMIN"));
        changeRole(alice, groupId, daveId, "ADMIN").andExpect(status().isOk());
        changeRole(bob, groupId, carolId, "ADMIN").andExpect(status().isForbidden());
        changeRole(alice, groupId, ownerId, "MEMBER").andExpect(status().isForbidden());
        changeRole(alice, groupId, carolId, "OWNER").andExpect(status().isBadRequest());

        remove(bob, groupId, daveId).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        remove(bob, groupId, ownerId).andExpect(status().isForbidden());
        remove(carol, groupId, daveId).andExpect(status().isForbidden());
        remove(bob, groupId, carolId).andExpect(status().isOk());
        remove(alice, groupId, ownerId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("OWNER_TRANSFER_REQUIRED"));
        send(post(GROUPS + "/" + groupId + "/leave"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 0))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("OWNER_TRANSFER_REQUIRED"));
        send(post(GROUPS + "/" + groupId + "/archive"), bob, null,
                Map.of("expectedRevision", groupRevision(groupId))).andExpect(status().isForbidden());

        send(post(GROUPS + "/" + groupId + "/transfer-owner"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(daveId),
                        "newOwnerMembershipId", daveId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.membership.role").value("OWNER"))
                .andExpect(jsonPath("$.data.group.myMembership.role").value("ADMIN"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_memberships WHERE group_id = ? AND role = 'OWNER'",
                Integer.class, groupId)).isEqualTo(1);
        // The former owner is now an ordinary admin: cannot remove the other admin, but may leave.
        remove(alice, groupId, bobId).andExpect(status().isForbidden());
        send(post(GROUPS + "/" + groupId + "/leave"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(ownerId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.membership.role").value("MEMBER"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_audit_events WHERE group_id = ? AND event_type = 'OWNERSHIP_TRANSFERRED'",
                Integer.class, groupId)).isEqualTo(1);
    }

    @Test
    void guessedIdsFromAnotherGroupAreNotFound() throws Exception {
        long mine = createGroup(alice, "Mine");
        long theirs = createGroup(dave, "Theirs");
        long theirMembership = myMembership(dave, theirs);
        long theirInvitation = data(invite(dave, "theirs-1", theirs, "USERNAME", "bob")).path("invitation").path("id").longValue();
        long theirLink = data(send(post(GROUPS + "/" + theirs + "/invite-links"), dave, null,
                Map.of("expectedGroupRevision", groupRevision(theirs), "clientRequestId", UUID.randomUUID().toString())))
                .path("link").path("id").longValue();
        long theirCategory = data(send(post(GROUPS + "/" + theirs + "/categories"), dave, null,
                Map.of("expectedGroupRevision", groupRevision(theirs), "name", "Fuel")).andExpect(status().isCreated()))
                .path("category").path("id").longValue();
        long rev = groupRevision(mine);

        mvc.perform(get(GROUPS + "/" + theirs).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));
        mvc.perform(get(GROUPS + "/999999").header("Authorization", alice.bearer())).andExpect(status().isNotFound());
        send(patch(GROUPS + "/" + theirs), alice, null, Map.of("expectedRevision", 0, "name", "Hijack"))
                .andExpect(status().isNotFound());
        remove(alice, mine, theirMembership).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("GROUP_MEMBER_NOT_FOUND"));
        send(post(GROUPS + "/" + mine + "/transfer-owner"), alice, null, Map.of("expectedGroupRevision", rev,
                "expectedMemberRevision", 0, "newOwnerMembershipId", theirMembership)).andExpect(status().isNotFound());
        send(post(GROUPS + "/" + mine + "/invitations/" + theirInvitation + "/revoke"), alice, null,
                Map.of("expectedGroupRevision", rev, "expectedRevision", 0))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_INVITATION_NOT_FOUND"));
        send(post(GROUPS + "/" + mine + "/invite-links/" + theirLink + "/revoke"), alice, null,
                Map.of("expectedGroupRevision", rev, "expectedRevision", 0)).andExpect(status().isNotFound());
        send(patch(GROUPS + "/" + mine + "/categories/" + theirCategory), alice, null,
                Map.of("expectedGroupRevision", rev, "expectedRevision", 0, "name", "Stolen"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_CATEGORY_NOT_FOUND"));
        send(post(INBOX + "/" + theirInvitation + "/accept"), alice, null, Map.of("expectedRevision", 0))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT name FROM expense_groups WHERE id = ?", String.class, theirs))
                .isEqualTo("Theirs");
        assertThat(jdbc.queryForObject("SELECT status FROM group_invitations WHERE id = ?", String.class, theirInvitation))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT status FROM group_invite_links WHERE id = ?", String.class, theirLink))
                .isEqualTo("ACTIVE");
    }

    // ---------------------------------------------------------------- archive and categories

    @Test
    void archiveRevokesInvitesAndLinksBlocksChangesAndRestoreReopens() throws Exception {
        long groupId = createGroup(alice, "Festival");
        String code = createLink(alice, groupId);
        long bobId = join(bob, code);
        long invitationId = data(invite(alice, "carol-1", groupId, "USERNAME", "carol")).path("invitation").path("id").longValue();
        send(post(GROUPS + "/" + groupId + "/categories"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "name", "Food")).andExpect(status().isCreated());

        JsonNode archived = data(send(post(GROUPS + "/" + groupId + "/archive"), alice, null,
                Map.of("expectedRevision", groupRevision(groupId))).andExpect(status().isOk()));
        assertThat(archived.path("status").stringValue()).isEqualTo("ARCHIVED");
        assertThat(archived.path("archivedAt").isNull()).isFalse();
        long rev = archived.path("revision").longValue();
        assertThat(jdbc.queryForObject("SELECT status FROM group_invitations WHERE id = ?", String.class, invitationId))
                .isEqualTo("REVOKED");
        send(post(LINKS + "/accept"), dave, null, Map.of("code", code)).andExpect(status().isGone());
        send(post(INBOX + "/" + invitationId + "/accept"), carol, null, Map.of("expectedRevision", 1))
                .andExpect(status().isGone());
        invite(alice, "dave-1", groupId, "USERNAME", "dave").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        send(post(GROUPS + "/" + groupId + "/categories"), alice, null, Map.of("expectedGroupRevision", rev, "name", "Taxi"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        remove(alice, groupId, bobId).andExpect(status().isConflict());
        send(patch(GROUPS + "/" + groupId), alice, null, Map.of("expectedRevision", rev, "name", "New"))
                .andExpect(status().isConflict());
        // History stays readable for members.
        mvc.perform(get(GROUPS + "/" + groupId + "/members").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get(GROUPS + "/" + groupId + "/activity").header("Authorization", bob.bearer()))
                .andExpect(status().isOk());
        send(post(GROUPS + "/" + groupId + "/restore"), bob, null, Map.of("expectedRevision", rev))
                .andExpect(status().isForbidden());

        send(post(GROUPS + "/" + groupId + "/restore"), alice, null, Map.of("expectedRevision", rev))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        send(post(GROUPS + "/" + groupId + "/restore"), alice, null, Map.of("expectedRevision", rev + 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_ARCHIVED"));
        send(post(LINKS + "/accept"), dave, null, Map.of("code", code)).andExpect(status().isGone());
        invite(alice, "dave-2", groupId, "USERNAME", "dave").andExpect(status().isCreated());
        assertThat(count("expense_groups")).isEqualTo(1);
    }

    @Test
    void categoriesAreManagerOwnedAndUniqueIgnoringCase() throws Exception {
        long groupId = createGroup(alice, "Flat");
        join(bob, createLink(alice, groupId));
        JsonNode created = data(send(post(GROUPS + "/" + groupId + "/categories"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "name", "Groceries"))
                .andExpect(status().isCreated())).path("category");
        long categoryId = created.path("id").longValue();
        send(post(GROUPS + "/" + groupId + "/categories"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "name", "  GROCERIES "))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("GROUP_CATEGORY_NAME_TAKEN"));
        send(post(GROUPS + "/" + groupId + "/categories"), bob, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "name", "Rent"))
                .andExpect(status().isForbidden());
        send(patch(GROUPS + "/" + groupId + "/categories/" + categoryId), alice, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0, "status", "INACTIVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.category.status").value("INACTIVE"));
        mvc.perform(get(GROUPS + "/" + groupId + "/categories").param("status", "ACTIVE")
                .header("Authorization", bob.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/categories").header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.items[0].name").value("Groceries"));
        mvc.perform(get(GROUPS + "/" + groupId + "/categories").header("Authorization", bob.bearer())
                .param("search", "CERI").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(categoryId));
        mvc.perform(get(GROUPS + "/" + groupId + "/categories").header("Authorization", bob.bearer())
                .param("search", "ceries").param("status", "ACTIVE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void activityIsRoleScopedAndNeverContainsSecrets() throws Exception {
        long groupId = createGroup(alice, "Trip");
        String code = createLink(alice, groupId);
        join(bob, code);
        JsonNode managerView = data(mvc.perform(get(GROUPS + "/" + groupId + "/activity")
                .header("Authorization", alice.bearer())));
        JsonNode memberView = data(mvc.perform(get(GROUPS + "/" + groupId + "/activity")
                .header("Authorization", bob.bearer())));
        assertThat(types(managerView)).contains("GROUP_CREATED", "LINK_CREATED", "MEMBER_JOINED");
        assertThat(types(memberView)).contains("GROUP_CREATED", "MEMBER_JOINED").doesNotContain("LINK_CREATED");
        assertThat(managerView.toString()).doesNotContain("mobile").doesNotContain(code.substring(2));
    }

    // ---------------------------------------------------------------- concurrency

    @Test
    void concurrentLinkJoinsByDifferentUsersAllSucceedOnce() throws Exception {
        long groupId = createGroup(alice, "Party");
        String code = createLink(alice, groupId);
        List<Actor> joiners = new ArrayList<>();
        for (int i = 0; i < 8; i++) joiners.add(actor("joiner" + i));
        List<Callable<JoinResponse>> tasks = new ArrayList<>();
        for (Actor joiner : joiners)
            tasks.add(() -> invitationService.acceptLink(joiner.user().getId(), json(Map.of("code", code))));
        List<JoinResponse> results = race(tasks);
        assertThat(results).allMatch(JoinResponse::joined);
        assertThat(results.stream().map(r -> r.group().myMembership().id()).distinct()).hasSize(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_memberships WHERE group_id = ? AND status = 'ACTIVE'",
                Integer.class, groupId)).isEqualTo(9);
        assertThat(groupRevision(groupId)).isEqualTo(9);
    }

    @Test
    void concurrentAcceptsBySameUserCreateOneMembership() throws Exception {
        long groupId = createGroup(alice, "Party");
        String code = createLink(alice, groupId);
        List<Callable<JoinResponse>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++)
            tasks.add(() -> invitationService.acceptLink(bob.user().getId(), json(Map.of("code", code))));
        List<JoinResponse> results = race(tasks);
        assertThat(results.stream().filter(JoinResponse::joined)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_memberships WHERE group_id = ?", Integer.class, groupId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_audit_events WHERE group_id = ? AND event_type = 'MEMBER_JOINED'",
                Integer.class, groupId)).isEqualTo(1);
    }

    @Test
    void concurrentInvitationsForOneTargetLeaveExactlyOnePending() throws Exception {
        long groupId = createGroup(alice, "Party");
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String key = "race-" + i;
            tasks.add(() -> {
                try {
                    return invitationService.invite(alice.user().getId(), key, groupId, json(Map.of(
                            "expectedGroupRevision", 0, "target", Map.of("kind", "USERNAME", "value", "bob"))));
                } catch (ApiException exception) {
                    return exception.getCode().name();
                }
            });
        }
        List<Object> results = race(tasks);
        assertThat(results.stream().filter(r -> !(r instanceof String))).hasSize(1);
        assertThat(results.stream().filter(r -> r instanceof String).map(String.class::cast))
                .allMatch(code -> code.equals("REVISION_CONFLICT") || code.equals("INVITATION_ALREADY_PENDING"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_invitations WHERE group_id = ?", Integer.class, groupId))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- helpers

    private Actor actor(String username) throws Exception {
        Actor actor = inactiveActor();
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", actor.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", username))))
                .andExpect(status().isCreated());
        return actor;
    }

    private Actor inactiveActor() {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987650%04d".formatted(phone++));
        return new Actor(user, "Bearer " + jwt.createAccessToken(user.getId()));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Actor actor, String key, Object body) throws Exception {
        request.header("Authorization", actor.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private ResultActions invite(Actor actor, String key, long groupId, String kind, String value) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/invitations"), actor, key, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "target", Map.of("kind", kind, "value", value)));
    }

    private ResultActions changeRole(Actor actor, long groupId, long membershipId, String role) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/members/" + membershipId + "/role"), actor, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(membershipId),
                "role", role));
    }

    private ResultActions remove(Actor actor, long groupId, long membershipId) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/members/" + membershipId + "/remove"), actor, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(membershipId)));
    }

    private long createGroup(Actor owner, String name) throws Exception {
        return data(send(post(GROUPS), owner, "create-" + UUID.randomUUID(),
                Map.of("name", name, "type", "SHARED_EXPENSES", "currency", "INR")).andExpect(status().isCreated()))
                .path("id").longValue();
    }

    private String createLink(Actor manager, long groupId) throws Exception {
        return data(send(post(GROUPS + "/" + groupId + "/invite-links"), manager, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "clientRequestId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).path("code").stringValue();
    }

    private long join(Actor actor, String code) throws Exception {
        return data(send(post(LINKS + "/accept"), actor, null, Map.of("code", code)).andExpect(status().isOk()))
                .path("group").path("myMembership").path("id").longValue();
    }

    private long groupRevision(long groupId) {
        return jdbc.queryForObject("SELECT revision FROM expense_groups WHERE id = ?", Long.class, groupId);
    }

    /** Guessed or foreign IDs have no row; any revision works because the request must fail before it is checked. */
    private long memberRevision(long membershipId) {
        List<Long> revisions = jdbc.queryForList("SELECT revision FROM group_memberships WHERE id = ?", Long.class,
                membershipId);
        return revisions.isEmpty() ? 0 : revisions.get(0);
    }

    private long myMembership(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", actor.bearer())))
                .path("myMembership").path("id").longValue();
    }

    private String userCode(Actor actor) {
        return jdbc.queryForObject("SELECT user_code FROM group_identities WHERE user_id = ?", String.class,
                actor.user().getId());
    }

    private String groupUserRef(Actor actor) {
        return jdbc.queryForObject("SELECT group_user_ref FROM group_identities WHERE user_id = ?", String.class,
                actor.user().getId());
    }

    private void expire(String table, long id) {
        jdbc.update("UPDATE " + table + " SET created_at = ?, expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(8 * 86400)), Timestamp.from(Instant.now().minusSeconds(86400)), id);
    }

    private static Set<String> types(JsonNode page) {
        Set<String> types = new HashSet<>();
        page.path("items").forEach(item -> types.add(item.path("type").stringValue()));
        return types;
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private JsonNode json(Map<String, ?> body) {
        return mapper.valueToTree(body);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return task.call();
            }));
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) results.add(future.get(60, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}

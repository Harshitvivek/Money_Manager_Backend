package com.moneymanager.user.service;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.ActivateRequest;
import com.moneymanager.user.dto.GroupIdentityDtos.GroupIdentityResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.GroupUserResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.LookupRequest;
import com.moneymanager.user.entity.GroupIdentity;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.GroupIdentityRepository;
import com.moneymanager.user.repository.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
public class GroupIdentityService {
    public static final String ACTIVATE_OPERATION = "GROUP_IDENTITY_ACTIVATE";
    static final int MAX_ACTIVATION_ATTEMPTS = 5;
    private static final String ACTIVATE_SCHEMA = "group-identity.activate.v1";
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{2,29}");
    private static final Pattern USER_CODE = Pattern.compile("U[0-9A-HJKMNP-TV-Z]{26}");
    /** Compared after lowercase normalization. */
    public static final Set<String> RESERVED_USERNAMES = Set.of("admin", "administrator", "root", "system", "support",
            "help", "security", "moneymanager", "money_manager", "api", "null", "undefined", "me", "owner", "group",
            "groups", "user", "users", "anonymous", "guest", "staff", "official", "everyone", "settings");
    private static final Logger log = LoggerFactory.getLogger(GroupIdentityService.class);

    private final boolean enabled;
    private final UserRepository users;
    private final GroupIdentityRepository identities;
    private final UserCodeGenerator codes;
    private final GroupIdentityRateLimiter limiter;
    private final FinancialIdempotencyStore idempotency;
    private final ObjectMapper mapper;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;

    public GroupIdentityService(@Value("${app.features.group-identity:false}") boolean enabled, UserRepository users,
                                GroupIdentityRepository identities, UserCodeGenerator codes,
                                GroupIdentityRateLimiter limiter, FinancialIdempotencyStore idempotency,
                                ObjectMapper mapper, PlatformTransactionManager transactionManager) {
        this.enabled = enabled;
        this.users = users;
        this.identities = identities;
        this.codes = codes;
        this.limiter = limiter;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reads.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.reads.setReadOnly(true);
    }

    public boolean enabled() {
        return enabled;
    }

    /** Reads are allowed while the gate is off so an existing identity is never hidden from its owner. */
    public GroupIdentityResponse get(Long userId) {
        return reads.execute(status -> {
            User user = users.findById(userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.USER_NOT_FOUND, "User not found"));
            return identities.findById(userId).map(identity -> response(identity, user))
                    .orElseGet(() -> new GroupIdentityResponse(false, null, null, null, null, null));
        });
    }

    /**
     * Each attempt runs in a fresh transaction: lock the user, check the existing identity, then insert. A unique
     * violation rolls the whole attempt back; it is then classified as a taken username or a code/reference collision,
     * and only the latter (or a deadlock) is retried with new random values, up to {@link #MAX_ACTIVATION_ATTEMPTS}.
     */
    public StoredResponse activate(Long userId, String idempotencyKey, ActivateRequest request) {
        if (idempotencyKey != null) FinancialIdempotencyStore.validateKey(idempotencyKey);
        requireEnabled();
        String username = normalizeUsername(request);
        if (!identities.existsById(userId)) limiter.consume(userId, GroupIdentityRateLimiter.Scope.ACTIVATION);
        for (int attempt = 1; attempt <= MAX_ACTIVATION_ATTEMPTS; attempt++) {
            String code = codes.next();
            String ref = codes.nextGroupUserRef();
            try {
                return writes.execute(status -> activateOnce(userId, idempotencyKey, username, code, ref));
            } catch (DataIntegrityViolationException collision) {
                boolean takenByOther = Boolean.TRUE.equals(reads.execute(status -> identities.findByUsername(username)
                        .map(owner -> !owner.getUserId().equals(userId)).orElse(false)));
                if (takenByOther) throw usernameTaken();
                log.info("Retrying group identity activation after a uniqueness collision attempt={}", attempt);
            } catch (PessimisticLockingFailureException lockFailure) {
                log.info("Retrying group identity activation after a lock failure attempt={}", attempt);
            }
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.GROUP_IDENTITY_UNAVAILABLE,
                "Unable to activate Groups right now. Please retry");
    }

    private StoredResponse activateOnce(Long userId, String key, String username, String code, String ref) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied"));
        String fingerprint = key == null ? null : idempotency.fingerprint(new ActivatePayload(ACTIVATE_SCHEMA, username));
        if (key != null) {
            Optional<StoredResponse> replay = idempotency.replay(userId, key, ACTIVATE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
        }
        Optional<GroupIdentity> existing = identities.findById(userId);
        if (existing.isPresent()) {
            if (!existing.get().getUsername().equals(username))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_IDENTITY_IMMUTABLE,
                        "Groups username cannot be changed");
            return result(user, key, fingerprint, HttpStatus.OK, response(existing.get(), user));
        }
        if (identities.findByUsername(username).isPresent()) throw usernameTaken();
        GroupIdentity identity = new GroupIdentity();
        identity.setUserId(userId);
        identity.setUsername(username);
        identity.setUserCode(code);
        identity.setGroupUserRef(ref);
        identity.setActivatedAt(Instant.now().truncatedTo(ChronoUnit.MICROS));
        identities.saveAndFlush(identity);
        return result(user, key, fingerprint, HttpStatus.CREATED, response(identity, user));
    }

    private StoredResponse result(User user, String key, String fingerprint, HttpStatus status, GroupIdentityResponse body) {
        if (key == null) return new StoredResponse(status.value(), mapper.writeValueAsString(ApiResponse.success(body)));
        return idempotency.record(user, key, ACTIVATE_OPERATION, fingerprint, status.value(), ApiResponse.success(body),
                Instant.now().truncatedTo(ChronoUnit.MICROS));
    }

    /** Exact match only; every miss (unknown, inactive, malformed or reserved) returns the same not-found error. */
    public GroupUserResponse lookup(Long userId, LookupRequest request) {
        requireEnabled();
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        if (request.getKind() != null && !Set.of("USERNAME", "USER_CODE").contains(request.getKind()))
            errors.put("kind", "Kind must be USERNAME or USER_CODE");
        if (request.getKind() == null) errors.putIfAbsent("kind", "Kind must be USERNAME or USER_CODE");
        if (request.getValue() == null) errors.putIfAbsent("value", "Value is required");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        if (!identities.existsById(userId))
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.GROUP_IDENTITY_REQUIRED,
                    "Activate Groups before looking up other users");
        limiter.consume(userId, GroupIdentityRateLimiter.Scope.LOOKUP);
        String value = request.getValue();
        Optional<GroupIdentity> found;
        if ("USERNAME".equals(request.getKind())) {
            found = USERNAME.matcher(value).matches()
                    ? identities.findByUsername(value.toLowerCase(Locale.ROOT)) : Optional.empty();
        } else {
            found = USER_CODE.matcher(value).matches() ? identities.findByUserCode(value) : Optional.empty();
        }
        GroupIdentity identity = found.orElseThrow(GroupIdentityService::userNotFound);
        User user = users.findById(identity.getUserId()).orElseThrow(GroupIdentityService::userNotFound);
        return new GroupUserResponse(identity.getUsername(), identity.getUserCode(), identity.getGroupUserRef(),
                user.getDisplayName());
    }

    static String normalizeUsername(ActivateRequest request) {
        Map<String, String> unknown = new LinkedHashMap<>(request.rejectedFields());
        unknown.remove("username");
        if (!unknown.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", unknown);
        String raw = request.getUsername();
        String problem = null;
        if (request.rejectedFields().containsKey("username")) problem = "Username must be a string";
        else if (raw == null) problem = "Username is required";
        else if (!USERNAME.matcher(raw).matches())
            problem = "Use 3-30 ASCII letters, digits or underscores, starting with a letter";
        else if (RESERVED_USERNAMES.contains(raw.toLowerCase(Locale.ROOT))) problem = "This username is reserved";
        if (problem != null)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.USERNAME_INVALID, "Invalid username",
                    Map.of("username", problem));
        return raw.toLowerCase(Locale.ROOT);
    }

    private void requireEnabled() {
        if (!enabled) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Groups are not enabled");
    }

    private static GroupIdentityResponse response(GroupIdentity identity, User user) {
        return new GroupIdentityResponse(true, identity.getUsername(), identity.getUserCode(),
                identity.getGroupUserRef(), user.getDisplayName(), identity.getActivatedAt());
    }

    private static ApiException usernameTaken() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.USERNAME_TAKEN, "Username is already taken");
    }

    private static ApiException userNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_USER_NOT_FOUND, "Group user not found");
    }

    record ActivatePayload(String schema, String username) {}
}

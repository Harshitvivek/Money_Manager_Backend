package com.moneymanager.user.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.entity.GroupIdentityRateLimit;
import com.moneymanager.user.repository.GroupIdentityRateLimitRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Database-backed per-user fixed-window limiter, shared by every application instance. Each attempt is counted in
 * its own committed transaction, so a later rejection (for example a not-found lookup) still consumes the attempt.
 */
@Component
public class GroupIdentityRateLimiter {
    public enum Scope { ACTIVATION, LOOKUP, INVITE_LINK }

    private final GroupIdentityRateLimitRepository counters;
    private final TransactionTemplate transactions;
    private final Duration activationWindow;
    private final int activationMax;
    private final Duration lookupWindow;
    private final int lookupMax;
    private final Duration inviteLinkWindow;
    private final int inviteLinkMax;

    public GroupIdentityRateLimiter(GroupIdentityRateLimitRepository counters, PlatformTransactionManager transactionManager,
                                    @Value("${app.groups.activation-window:1h}") Duration activationWindow,
                                    @Value("${app.groups.activation-max-attempts:10}") int activationMax,
                                    @Value("${app.groups.lookup-window:1m}") Duration lookupWindow,
                                    @Value("${app.groups.lookup-max-requests:20}") int lookupMax,
                                    @Value("${app.groups.invite-link-window:1m}") Duration inviteLinkWindow,
                                    @Value("${app.groups.invite-link-max-requests:10}") int inviteLinkMax) {
        if (invalid(activationWindow) || invalid(lookupWindow) || invalid(inviteLinkWindow) || activationMax < 1
                || lookupMax < 1 || inviteLinkMax < 1) {
            throw new IllegalStateException("Group identity rate limits must use positive windows and request counts");
        }
        this.counters = counters;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.activationWindow = activationWindow;
        this.activationMax = activationMax;
        this.lookupWindow = lookupWindow;
        this.lookupMax = lookupMax;
        this.inviteLinkWindow = inviteLinkWindow;
        this.inviteLinkMax = inviteLinkMax;
    }

    public void consume(Long userId, Scope scope) {
        Duration window = switch (scope) {
            case ACTIVATION -> activationWindow;
            case LOOKUP -> lookupWindow;
            case INVITE_LINK -> inviteLinkWindow;
        };
        int max = switch (scope) {
            case ACTIVATION -> activationMax;
            case LOOKUP -> lookupMax;
            case INVITE_LINK -> inviteLinkMax;
        };
        boolean allowed;
        try {
            allowed = Boolean.TRUE.equals(transactions.execute(status -> attempt(userId, scope, window, max)));
        } catch (DataIntegrityViolationException firstCounterRace) {
            allowed = Boolean.TRUE.equals(transactions.execute(status -> attempt(userId, scope, window, max)));
        }
        if (!allowed) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.GROUP_IDENTITY_RATE_LIMITED,
                    "Too many requests. Please try again later");
        }
    }

    private boolean attempt(Long userId, Scope scope, Duration window, int max) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        GroupIdentityRateLimit.Key key = new GroupIdentityRateLimit.Key(userId, scope.name());
        GroupIdentityRateLimit counter = counters.findForUpdate(key).orElse(null);
        if (counter == null) {
            counter = new GroupIdentityRateLimit();
            counter.setId(key);
            counter.setWindowStartedAt(now);
            counter.setRequestCount(1);
            counters.saveAndFlush(counter);
            return true;
        }
        if (!now.isBefore(counter.getWindowStartedAt().plus(window))) {
            counter.setWindowStartedAt(now);
            counter.setRequestCount(0);
        }
        if (counter.getRequestCount() >= max) return false;
        counter.setRequestCount(counter.getRequestCount() + 1);
        return true;
    }

    private static boolean invalid(Duration window) {
        return window == null || window.isNegative() || window.isZero();
    }
}

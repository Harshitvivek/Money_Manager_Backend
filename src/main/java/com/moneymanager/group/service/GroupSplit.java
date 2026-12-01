package com.moneymanager.group.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/**
 * Exact shared-expense split arithmetic (spec section 3). Everything runs on {@link BigInteger} paise, because the
 * maximum amount does not fit a {@code long}. EQUAL uses unit weights and PERCENT uses integer ten-thousandths of a
 * percent (denominator 1,000,000). Each participant first receives {@code floor(total * weight / sum)}; the remaining
 * paise go one each by descending remainder, ties by ascending membership ID. EXACT amounts must sum to the total.
 */
public final class GroupSplit {
    public static final String EQUAL = "EQUAL";
    public static final String EXACT = "EXACT";
    public static final String PERCENT = "PERCENT";
    public static final Set<String> METHODS = Set.of(EQUAL, EXACT, PERCENT);
    public static final int MAX_PARTICIPANTS = 200;
    static final BigDecimal MIN_POSITIVE = new BigDecimal("0.01");
    static final BigDecimal HUNDRED = new BigDecimal("100.0000");
    private static final BigInteger PERCENT_DENOMINATOR = BigInteger.valueOf(1_000_000);

    private GroupSplit() {}

    /** One submitted participant; {@code amount} is set for EXACT and {@code percentage} for PERCENT. */
    public record Share(Long membershipId, BigDecimal amount, BigDecimal percentage) {}

    /**
     * Canonical result for one participant. {@code baseAmount} is the floor before remainder distribution and
     * {@code remainderAwarded} tells whether this participant received one of the leftover paise.
     */
    public record Allocation(Long membershipId, BigDecimal amount, BigDecimal percentage, BigDecimal baseAmount,
                             boolean remainderAwarded) {}

    /** Allocations are ordered by ascending membership ID. */
    public record Result(String method, BigDecimal total, List<Allocation> allocations, int remainderPaise) {}

    public static Result allocate(String method, BigDecimal total, List<Share> shares) {
        if (!METHODS.contains(method)) throw split("split.method", "Method must be EQUAL, EXACT or PERCENT");
        if (shares == null || shares.isEmpty()) throw split("split.participants", "Select at least one participant");
        if (shares.size() > MAX_PARTICIPANTS)
            throw split("split.participants", "At most " + MAX_PARTICIPANTS + " participants are allowed");
        Set<Long> seen = new HashSet<>();
        for (Share share : shares) {
            if (!seen.add(share.membershipId()))
                throw split("split.participants", "A participant can appear only once");
        }
        List<Share> ordered = shares.stream().sorted(Comparator.comparing(Share::membershipId)).toList();
        Result result = switch (method) {
            case EXACT -> exact(total, ordered);
            case PERCENT -> weighted(method, total, ordered, ordered.stream()
                    .map(share -> share.percentage().movePointRight(4).toBigIntegerExact()).toList(), PERCENT_DENOMINATOR);
            default -> weighted(method, total, ordered, ordered.stream().map(share -> BigInteger.ONE).toList(),
                    BigInteger.valueOf(ordered.size()));
        };
        if (result.allocations().stream().noneMatch(allocation -> allocation.amount().signum() > 0))
            throw split("split.participants", "At least one share must be positive");
        return result;
    }

    private static Result exact(BigDecimal total, List<Share> shares) {
        BigDecimal sum = BigDecimal.ZERO;
        List<Allocation> allocations = new ArrayList<>();
        for (Share share : shares) {
            sum = sum.add(share.amount());
            allocations.add(new Allocation(share.membershipId(), share.amount(), null, share.amount(), false));
        }
        if (sum.compareTo(total) != 0)
            throw split("split.participants", "Exact shares must add up to the expense amount");
        return new Result(EXACT, total, List.copyOf(allocations), 0);
    }

    private static Result weighted(String method, BigDecimal total, List<Share> shares, List<BigInteger> weights,
                                   BigInteger denominator) {
        if (PERCENT.equals(method)) {
            BigInteger sum = weights.stream().reduce(BigInteger.ZERO, BigInteger::add);
            if (!sum.equals(PERCENT_DENOMINATOR))
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PERCENTAGE, "Invalid percentages",
                        Map.of("split.participants", "Percentages must add up to exactly 100.0000"));
        }
        BigInteger paise = total.movePointRight(2).toBigIntegerExact();
        int n = shares.size();
        BigInteger[] base = new BigInteger[n];
        BigInteger[] remainder = new BigInteger[n];
        BigInteger assigned = BigInteger.ZERO;
        for (int i = 0; i < n; i++) {
            BigInteger[] qr = paise.multiply(weights.get(i)).divideAndRemainder(denominator);
            base[i] = qr[0];
            remainder[i] = qr[1];
            assigned = assigned.add(qr[0]);
        }
        // The leftover is sum(remainder)/denominator, which is below n, so it fits an int.
        int leftover = paise.subtract(assigned).intValueExact();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) order.add(i);
        order.sort(Comparator.<Integer, BigInteger>comparing(i -> remainder[i]).reversed()
                .thenComparing(i -> shares.get(i).membershipId()));
        boolean[] awarded = new boolean[n];
        for (int k = 0; k < leftover; k++) awarded[order.get(k)] = true;
        List<Allocation> allocations = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            BigInteger amount = awarded[i] ? base[i].add(BigInteger.ONE) : base[i];
            allocations.add(new Allocation(shares.get(i).membershipId(), new BigDecimal(amount, 2),
                    PERCENT.equals(method) ? shares.get(i).percentage() : null, new BigDecimal(base[i], 2), awarded[i]));
        }
        return new Result(method, total, List.copyOf(allocations), leftover);
    }

    /** Positive (or, for shares, non-negative) INR amount: at most 17 integer and 2 decimal digits, scaled to 2. */
    public static BigDecimal amount(String field, BigDecimal value, boolean allowZero) {
        if (value == null) throw invalidAmount(field, "Amount is required and must be a JSON number");
        BigDecimal stripped = value.stripTrailingZeros();
        int fraction = Math.max(stripped.scale(), 0);
        int integer = stripped.precision() - stripped.scale();
        if (fraction > 2 || integer > 17)
            throw invalidAmount(field, "Amount must have at most 17 integer and 2 decimal digits");
        if (value.signum() < 0 || (!allowZero && value.compareTo(MIN_POSITIVE) < 0))
            throw invalidAmount(field, allowZero ? "Amount cannot be negative" : "Amount must be at least 0.01");
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** Percentage from 0 to 100 with at most four decimal places, scaled to 4. */
    public static BigDecimal percentage(String field, BigDecimal value) {
        if (value == null)
            throw invalidPercentage(field, "Percentage is required and must be a JSON number");
        BigDecimal stripped = value.stripTrailingZeros();
        if (Math.max(stripped.scale(), 0) > 4)
            throw invalidPercentage(field, "Percentage must have at most 4 decimal places");
        if (value.signum() < 0 || value.compareTo(HUNDRED) > 0)
            throw invalidPercentage(field, "Percentage must be between 0 and 100");
        return value.setScale(4, RoundingMode.UNNECESSARY);
    }

    /** Human-readable account of how the canonical amounts were produced. */
    public static String explanation(Result result) {
        return switch (result.method()) {
            case EXACT -> "Exact amounts were used as entered; no rounding was needed.";
            case PERCENT -> result.remainderPaise() == 0
                    ? "Each share is the percentage of the total; every share was exact in paise."
                    : "Each share is the percentage of the total rounded down to the paisa; the remaining "
                    + result.remainderPaise() + " paise went one each to the largest remainders, ties by lowest member ID.";
            default -> result.remainderPaise() == 0
                    ? "The total divides equally in paise."
                    : "The total was divided equally and rounded down to the paisa; the remaining "
                    + result.remainderPaise() + " paise went one each to the lowest member IDs.";
        };
    }

    static ApiException split(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_SPLIT, "Invalid split", Map.of(field, message));
    }

    static ApiException invalidAmount(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_AMOUNT, "Invalid amount", Map.of(field, message));
    }

    private static ApiException invalidPercentage(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PERCENTAGE, "Invalid percentage",
                Map.of(field, message));
    }
}

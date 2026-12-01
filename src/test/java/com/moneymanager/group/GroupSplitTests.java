package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.service.GroupSplit;
import com.moneymanager.group.service.GroupSplit.Allocation;
import com.moneymanager.group.service.GroupSplit.Result;
import com.moneymanager.group.service.GroupSplit.Share;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class GroupSplitTests {

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static Share equal(long id) {
        return new Share(id, null, null);
    }

    private static Share pct(long id, String percentage) {
        return new Share(id, null, d(percentage));
    }

    private static Share exact(long id, String amount) {
        return new Share(id, d(amount), null);
    }

    private static List<String> amounts(Result result) {
        return result.allocations().stream().map(a -> a.amount().toPlainString()).toList();
    }

    private static ErrorCode code(Runnable call) {
        try {
            call.run();
        } catch (ApiException e) {
            return e.getCode();
        }
        throw new AssertionError("expected ApiException");
    }

    @Test
    void equalHundredByThreeGivesTheExtraPaisaToTheLowestMembershipId() {
        Result result = GroupSplit.allocate(GroupSplit.EQUAL, d("100.00"), List.of(equal(30), equal(10), equal(20)));
        assertThat(result.allocations()).extracting(Allocation::membershipId).containsExactly(10L, 20L, 30L);
        assertThat(amounts(result)).containsExactly("33.34", "33.33", "33.33");
        assertThat(result.remainderPaise()).isEqualTo(1);
        assertThat(result.allocations()).extracting(Allocation::remainderAwarded).containsExactly(true, false, false);
        assertThat(result.allocations().get(0).baseAmount()).isEqualByComparingTo("33.33");
        assertThat(GroupSplit.explanation(result)).contains("1 paise");
    }

    @Test
    void equalSplitsCoverSmallTotalsAndExactDivision() {
        assertThat(amounts(GroupSplit.allocate(GroupSplit.EQUAL, d("0.02"), List.of(equal(1), equal(2), equal(3)))))
                .containsExactly("0.01", "0.01", "0.00");
        Result even = GroupSplit.allocate(GroupSplit.EQUAL, d("90.00"), List.of(equal(1), equal(2), equal(3)));
        assertThat(amounts(even)).containsExactly("30.00", "30.00", "30.00");
        assertThat(even.remainderPaise()).isZero();
    }

    @Test
    void percentageRemaindersGoToLargestFractionThenLowestId() {
        // 5 paise * 33.3333% = 1.666665 -> 1; 5 * 33.3334% = 1.66667 -> 1; leftover 2 paise.
        // Remainders: 666665, 666665, 666670 (in millionths) -> member 3 first, then member 1 by ID.
        Result result = GroupSplit.allocate(GroupSplit.PERCENT, d("0.05"),
                List.of(pct(1, "33.3333"), pct(2, "33.3333"), pct(3, "33.3334")));
        assertThat(amounts(result)).containsExactly("0.02", "0.01", "0.02");
        assertThat(result.remainderPaise()).isEqualTo(2);
        assertThat(result.allocations().get(2).percentage()).isEqualByComparingTo("33.3334");

        Result tidy = GroupSplit.allocate(GroupSplit.PERCENT, d("1000.00"),
                List.of(pct(1, "12.5"), pct(2, "87.5")));
        assertThat(amounts(tidy)).containsExactly("125.00", "875.00");
        assertThat(tidy.remainderPaise()).isZero();
    }

    @Test
    void zeroSharesAreAllowedButAtLeastOneMustBePositive() {
        Result result = GroupSplit.allocate(GroupSplit.PERCENT, d("10.00"), List.of(pct(1, "0"), pct(2, "100")));
        assertThat(amounts(result)).containsExactly("0.00", "10.00");
        assertThat(amounts(GroupSplit.allocate(GroupSplit.EQUAL, d("0.01"), List.of(equal(1), equal(2)))))
                .containsExactly("0.01", "0.00");
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.EXACT, d("0.00"), List.of(exact(1, "0.00")))))
                .isEqualTo(ErrorCode.INVALID_SPLIT);
    }

    @Test
    void exactAmountsMustMatchTheTotal() {
        assertThat(amounts(GroupSplit.allocate(GroupSplit.EXACT, d("100.00"),
                List.of(exact(2, "60.00"), exact(1, "40.00"))))).containsExactly("40.00", "60.00");
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.EXACT, d("100.00"),
                List.of(exact(1, "60.00"), exact(2, "39.99"))))).isEqualTo(ErrorCode.INVALID_SPLIT);
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.PERCENT, d("100.00"),
                List.of(pct(1, "50"), pct(2, "49.9999"))))).isEqualTo(ErrorCode.INVALID_PERCENTAGE);
    }

    @Test
    void participantsMustBeDistinctAndBounded() {
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.EQUAL, d("1.00"), List.of(equal(1), equal(1)))))
                .isEqualTo(ErrorCode.INVALID_SPLIT);
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.EQUAL, d("1.00"), List.of())))
                .isEqualTo(ErrorCode.INVALID_SPLIT);
        List<Share> many = new ArrayList<>();
        for (long i = 1; i <= GroupSplit.MAX_PARTICIPANTS + 1; i++) many.add(equal(i));
        assertThat(code(() -> GroupSplit.allocate(GroupSplit.EQUAL, d("1000.00"), many)))
                .isEqualTo(ErrorCode.INVALID_SPLIT);
    }

    @Test
    void maximumAmountSplitsExactlyWithoutOverflow() {
        BigDecimal max = d("99999999999999999.99");
        Result result = GroupSplit.allocate(GroupSplit.EQUAL, GroupSplit.amount("amount", max, false),
                List.of(equal(1), equal(2), equal(3)));
        assertThat(amounts(result)).containsExactly("33333333333333333.33", "33333333333333333.33",
                "33333333333333333.33");
        assertThat(result.allocations().stream().map(Allocation::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(max);
    }

    @Test
    void amountAndPercentageValidationRejectsUnsafeValues() {
        assertThat(GroupSplit.amount("amount", d("12.5"), false).toPlainString()).isEqualTo("12.50");
        assertThat(GroupSplit.amount("amount", d("12.500"), false).toPlainString()).isEqualTo("12.50");
        assertThat(GroupSplit.amount("share", d("0"), true).toPlainString()).isEqualTo("0.00");
        for (String bad : List.of("0", "0.00", "-1", "0.001", "100000000000000000"))
            assertThat(code(() -> GroupSplit.amount("amount", d(bad), false))).as(bad).isEqualTo(ErrorCode.INVALID_AMOUNT);
        assertThat(code(() -> GroupSplit.amount("share", d("-0.01"), true))).isEqualTo(ErrorCode.INVALID_AMOUNT);
        assertThat(code(() -> GroupSplit.amount("amount", null, false))).isEqualTo(ErrorCode.INVALID_AMOUNT);

        assertThat(GroupSplit.percentage("p", d("33.3")).toPlainString()).isEqualTo("33.3000");
        for (String bad : List.of("-0.0001", "100.0001", "1.00001"))
            assertThat(code(() -> GroupSplit.percentage("p", d(bad)))).as(bad).isEqualTo(ErrorCode.INVALID_PERCENTAGE);
        assertThatThrownBy(() -> GroupSplit.allocate("SHARES", d("1.00"), List.of(equal(1))))
                .isInstanceOf(ApiException.class);
    }
}

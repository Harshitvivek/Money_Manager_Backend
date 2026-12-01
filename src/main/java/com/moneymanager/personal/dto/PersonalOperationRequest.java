package com.moneymanager.personal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.moneymanager.account.dto.AccountRequests.ExactDecimalDeserializer;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.annotation.JsonDeserialize;

@Getter @Setter
public class PersonalOperationRequest {
    private String kind;
    @Setter(AccessLevel.NONE)
    private BigDecimal attributableAmount;
    @Setter(AccessLevel.NONE)
    private BigDecimal paidAmount;
    @Setter(AccessLevel.NONE)
    private BigDecimal ownExpenseAmount;
    private Long payerPersonAccountId;
    private Long moneyAccountId;
    private Long expenseCategoryId;
    private List<Share> shares;
    private LocalDate transactionDate;
    private String description;
    @Getter(AccessLevel.NONE)
    private final Map<String, String> rejectedFields = new LinkedHashMap<>();
    @Getter(AccessLevel.NONE)
    private final java.util.Set<String> presentFields = new java.util.HashSet<>();

    @JsonSetter("attributableAmount")
    @JsonDeserialize(using = ExactDecimalDeserializer.class)
    public void readAttributableAmount(BigDecimal value) {
        presentFields.add("attributableAmount");
        attributableAmount = value;
    }

    @JsonSetter("paidAmount")
    @JsonDeserialize(using = ExactDecimalDeserializer.class)
    public void readPaidAmount(BigDecimal value) {
        presentFields.add("paidAmount");
        paidAmount = value;
    }

    @JsonSetter("ownExpenseAmount")
    @JsonDeserialize(using = ExactDecimalDeserializer.class)
    public void readOwnExpenseAmount(BigDecimal value) {
        presentFields.add("ownExpenseAmount");
        ownExpenseAmount = value;
    }

    @JsonAnySetter
    public void rejectField(String name, Object value) {
        rejectedFields.put(name, "Field is not accepted");
    }

    public Map<String, String> rejectedFields() {
        return rejectedFields;
    }

    /** True when the JSON contained the amount field, even if its value was not an exact JSON number. */
    public boolean hasAmountField(String name) {
        return presentFields.contains(name);
    }

    @Getter @Setter
    public static class Share {
        private Long personAccountId;
        @Setter(AccessLevel.NONE)
        private BigDecimal amount;
        @Getter(AccessLevel.NONE)
        private boolean amountPresent;
        @Getter(AccessLevel.NONE)
        private final Map<String, String> rejectedFields = new LinkedHashMap<>();

        @JsonSetter("amount")
        @JsonDeserialize(using = ExactDecimalDeserializer.class)
        public void readAmount(BigDecimal value) {
            amountPresent = true;
            amount = value;
        }

        @JsonAnySetter
        public void rejectField(String name, Object value) {
            rejectedFields.put(name, "Field is not accepted");
        }

        public Map<String, String> rejectedFields() {
            return rejectedFields;
        }

        public boolean hasAmountField() {
            return amountPresent;
        }
    }
}

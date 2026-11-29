package com.moneymanager.repayment.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.moneymanager.account.dto.AccountRequests.ExactDecimalDeserializer;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.annotation.JsonDeserialize;

@Getter @Setter
public class RepaymentRequest {
    @NotNull(message = "Original transaction is required") @Positive(message = "Original transaction ID must be positive")
    private Long originalTransactionId;
    @NotNull(message = "Amount is required")
    @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
    @Digits(integer = 17, fraction = 2, message = "Amount must have at most 17 integer and 2 decimal digits")
    private BigDecimal amount;
    @NotNull(message = "Money account is required") @Positive(message = "Account ID must be positive")
    private Long accountId;
    @NotNull(message = "Transaction date is required")
    private LocalDate transactionDate;
    @Size(max = 500, message = "Description must be at most 500 characters")
    private String description;
    @Getter(AccessLevel.NONE)
    private final Map<String, String> rejectedFields = new LinkedHashMap<>();

    @JsonSetter("amount")
    @JsonDeserialize(using = ExactDecimalDeserializer.class)
    public void readAmount(BigDecimal amount) {
        this.amount = amount;
    }

    @JsonAnySetter
    public void rejectField(String name, Object value) {
        rejectedFields.put(name, "Field is not accepted");
    }

    public Map<String, String> rejectedFields() {
        return rejectedFields;
    }
}
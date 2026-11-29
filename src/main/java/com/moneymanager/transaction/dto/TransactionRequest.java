package com.moneymanager.transaction.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.moneymanager.account.dto.AccountRequests.ExactDecimalDeserializer;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import lombok.AccessLevel;
import tools.jackson.databind.annotation.JsonDeserialize;

@Getter @Setter
public class TransactionRequest {
    private String type;
    @NotNull(message = "Amount is required")
    @DecimalMin(value = "0.01", message = "Amount must be greater than zero")
    @Digits(integer = 17, fraction = 2, message = "Amount must have at most 17 integer and 2 decimal digits")
    private BigDecimal amount;
    @NotNull(message = "Transaction date is required")
    private LocalDate transactionDate;
    private Long sourceAccountId;
    private Long destinationAccountId;
    private Long personAccountId;
    private Long categoryId;
    private LocalDate dueDate;
    @Size(max = 500, message = "Description must be at most 500 characters")
    private String description;
    @Size(max = 2000, message = "Notes must be at most 2000 characters")
    private String notes;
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
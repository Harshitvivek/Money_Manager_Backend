package com.moneymanager.personal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.moneymanager.account.dto.AccountRequests.ExactDecimalDeserializer;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.annotation.JsonDeserialize;

@Getter @Setter
public class PersonalDebtPaymentRequest {
    private Integer expectedRevision;
    @Setter(AccessLevel.NONE)
    private BigDecimal amount;
    private Long moneyAccountId;
    private LocalDate transactionDate;
    private String description;
    @Getter(AccessLevel.NONE)
    private final Map<String, String> rejectedFields = new LinkedHashMap<>();

    @JsonSetter("amount")
    @JsonDeserialize(using = ExactDecimalDeserializer.class)
    public void readAmount(BigDecimal value) {
        amount = value;
    }

    @JsonAnySetter
    public void rejectField(String name, Object value) {
        rejectedFields.put(name, "Field is not accepted");
    }

    public Map<String, String> rejectedFields() {
        return rejectedFields;
    }
}

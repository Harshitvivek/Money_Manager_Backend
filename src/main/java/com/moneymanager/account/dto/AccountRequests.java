package com.moneymanager.account.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public final class AccountRequests {
    private AccountRequests() {
    }

    public static class UpdateAccount {
        @NotBlank(message = "Account name is required")
        @Size(max = 100, message = "Account name must be at most 100 characters")
        private String name;
        @Size(max = 500, message = "Description must be at most 500 characters")
        private String description;
        private final Map<String, String> rejectedFields = new LinkedHashMap<>();

        public String getName() {
            return name;
        }

        @JsonSetter("name")
        public void readName(JsonNode value) {
            if (value == null || value.isNull()) {
                name = null;
            } else if (value.isString()) {
                name = value.stringValue();
            } else {
                rejectedFields.put("name", "Account name must be a string");
            }
        }

        public String getDescription() {
            return description;
        }

        @JsonSetter("description")
        public void readDescription(JsonNode value) {
            if (value == null || value.isNull()) {
                description = null;
            } else if (value.isString()) {
                description = value.stringValue();
            } else {
                rejectedFields.put("description", "Description must be a string");
            }
        }

        @JsonAnySetter
        public void rejectField(String name, Object value) {
            rejectedFields.put(name, "Field is not editable");
        }

        public Map<String, String> rejectedFields() {
            return rejectedFields;
        }
    }

    public static class CreateAccount extends UpdateAccount {
        private String accountGroup;
        private String accountType;
        @NotNull(message = "Opening balance is required")
        @Digits(integer = 17, fraction = 2, message = "Opening balance must have at most 17 integer and 2 decimal digits")
        private BigDecimal openingBalance;

        public String getAccountGroup() {
            return accountGroup;
        }

        public void setAccountGroup(String accountGroup) {
            this.accountGroup = accountGroup;
        }

        public String getAccountType() {
            return accountType;
        }

        public void setAccountType(String accountType) {
            this.accountType = accountType;
        }

        public BigDecimal getOpeningBalance() {
            return openingBalance;
        }

        @JsonSetter("openingBalance")
        @JsonDeserialize(using = ExactDecimalDeserializer.class)
        public void readOpeningBalance(BigDecimal value) {
            openingBalance = value;
        }
    }

    public static class ExactDecimalDeserializer extends ValueDeserializer<BigDecimal> {
        @Override
        public BigDecimal deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken().isNumeric()) {
                return parser.getDecimalValue();
            }
            parser.skipChildren();
            return null;
        }
    }
}
package com.moneymanager.personal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

/** Correction ({@code replacement} required) or reversal ({@code replacement} rejected) of a personal operation. */
@Getter @Setter
public class PersonalOperationChangeRequest {
    private Integer expectedRevision;
    private String reason;
    private PersonalOperationRequest replacement;
    @Getter(AccessLevel.NONE)
    private final Map<String, String> rejectedFields = new LinkedHashMap<>();

    @JsonAnySetter
    public void rejectField(String name, Object value) {
        rejectedFields.put(name, "Field is not accepted");
    }

    public Map<String, String> rejectedFields() {
        return rejectedFields;
    }
}

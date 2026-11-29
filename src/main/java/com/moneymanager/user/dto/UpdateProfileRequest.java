package com.moneymanager.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

public class UpdateProfileRequest {
    @NotBlank(message = "Display name is required")
    @Size(max = 100, message = "Display name must be at most 100 characters")
    @Pattern(regexp = "[\\p{L}\\p{M}\\p{N} .,'-]*", message = "Display name contains invalid characters")
    private String displayName;

    private final Map<String, String> rejectedFields = new LinkedHashMap<>();

    public String getDisplayName() {
        return displayName;
    }

    @JsonSetter("displayName")
    public void setDisplayName(JsonNode value) {
        if (value == null || value.isNull()) {
            displayName = null;
        } else if (value.isString()) {
            displayName = value.stringValue();
        } else {
            rejectedFields.put("displayName", "Display name must be a string");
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
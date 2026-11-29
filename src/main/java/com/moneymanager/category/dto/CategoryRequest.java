package com.moneymanager.category.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

public class CategoryRequest {
    @NotBlank(message = "Category name is required")
    @Size(max = 100, message = "Category name must be at most 100 characters")
    private String name;
    private String type;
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
            rejectedFields.put("name", "Category name must be a string");
        }
    }

    public String getType() {
        return type;
    }

    @JsonSetter("type")
    public void readType(JsonNode value) {
        if (value == null || value.isNull()) {
            type = null;
        } else if (value.isString()) {
            type = value.stringValue();
        } else {
            rejectedFields.put("type", "Category type must be a string");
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
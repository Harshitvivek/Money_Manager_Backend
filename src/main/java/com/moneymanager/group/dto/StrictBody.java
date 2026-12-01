package com.moneymanager.group.dto;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * Strict reader for group request bodies: the body must be a JSON object, unknown fields are rejected and every
 * field must have the documented JSON type. Errors are collected per field and never echo submitted values.
 */
public final class StrictBody {
    private final JsonNode node;
    private final Map<String, String> errors;
    private final String prefix;

    private StrictBody(JsonNode node, Set<String> allowed, Map<String, String> errors, String prefix) {
        this.node = node;
        this.errors = errors;
        this.prefix = prefix;
        if (node == null || !node.isObject()) {
            errors.put(prefix.isEmpty() ? "body" : prefix.substring(0, prefix.length() - 1),
                    "Request body must be a JSON object");
            return;
        }
        for (String name : node.propertyNames()) {
            if (!allowed.contains(name)) errors.put(prefix + name, "Field is not accepted");
        }
    }

    public static StrictBody of(JsonNode node, String... allowed) {
        return new StrictBody(node, Set.of(allowed), new LinkedHashMap<>(), "");
    }

    private JsonNode field(String name) {
        if (node == null || !node.isObject()) return null;
        JsonNode value = node.get(name);
        return value == null || value.isNull() ? null : value;
    }

    public boolean has(String name) {
        return field(name) != null;
    }

    public String text(String name, boolean required) {
        JsonNode value = field(name);
        if (value == null) {
            if (required) reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isString()) {
            reject(name, label(name) + " must be a string");
            return null;
        }
        return value.stringValue();
    }

    /** Required non-negative integer revision. */
    public Long revision(String name) {
        JsonNode value = field(name);
        if (value == null) {
            reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            reject(name, label(name) + " must be a non-negative integer");
            return null;
        }
        return value.longValue();
    }

    /** Required positive integer identifier. */
    public Long id(String name) {
        JsonNode value = field(name);
        if (value == null) {
            reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            reject(name, label(name) + " must be a positive integer");
            return null;
        }
        return value.longValue();
    }

    /** Nested object read with its own strict field set; its errors are reported as {@code name.field}. */
    public StrictBody object(String name, String... allowed) {
        JsonNode value = field(name);
        if (value == null) {
            reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isObject()) {
            reject(name, label(name) + " must be an object");
            return null;
        }
        return new StrictBody(value, Set.of(allowed), errors, prefix + name + ".");
    }

    /**
     * Exact JSON number (never a string). The body must have been parsed with big-decimal floats, so a binary
     * floating-point node is rejected rather than converted lossily. Range/scale rules belong to the caller.
     */
    public BigDecimal decimal(String name, boolean required) {
        JsonNode value = field(name);
        if (value == null) {
            if (required) reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isNumber() || !(value.isIntegralNumber() || value.isBigDecimal())) {
            reject(name, label(name) + " must be a JSON number");
            return null;
        }
        return value.decimalValue();
    }

    /** Required non-empty array of objects, each read strictly; errors are reported as {@code name[i].field}. */
    public List<StrictBody> array(String name, int maxSize, String... allowed) {
        JsonNode value = field(name);
        if (value == null) {
            reject(name, label(name) + " is required");
            return null;
        }
        if (!value.isArray()) {
            reject(name, label(name) + " must be an array");
            return null;
        }
        if (value.isEmpty() || value.size() > maxSize) {
            reject(name, label(name) + " must contain between 1 and " + maxSize + " items");
            return null;
        }
        List<StrictBody> items = new ArrayList<>();
        for (int i = 0; i < value.size(); i++)
            items.add(new StrictBody(value.get(i), Set.of(allowed), errors, prefix + name + "[" + i + "]."));
        return items;
    }

    public void reject(String name, String message) {
        errors.putIfAbsent(prefix + name, message);
    }

    public boolean hasError(String name) {
        return errors.containsKey(prefix + name);
    }

    public boolean valid() {
        return errors.isEmpty();
    }

    public Map<String, String> errors() {
        return errors;
    }

    public void throwIfInvalid() {
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
    }

    private static String label(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}

package com.moneymanager.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

public final class GroupIdentityDtos {
    private GroupIdentityDtos() {}

    /** Own Groups identity. Identity fields are null while inactive. */
    public record GroupIdentityResponse(boolean activated, String username, String userCode, String groupUserRef,
                                        String displayName, Instant activatedAt) {}

    /**
     * Minimal public identity of another activated user. {@code groupUserRef} is the stable, random, opaque reference
     * used to target invitations; it is not an internal ID, credential or invitation token.
     */
    public record GroupUserResponse(String username, String userCode, String groupUserRef, String displayName) {}

    public static class ActivateRequest {
        private String username;
        private final Map<String, String> rejectedFields = new LinkedHashMap<>();

        public String getUsername() {
            return username;
        }

        @JsonSetter("username")
        public void setUsername(JsonNode value) {
            if (value != null && value.isString()) username = value.stringValue();
            else rejectedFields.put("username", "Username must be a string");
        }

        @JsonAnySetter
        public void rejectField(String name, Object value) {
            rejectedFields.put(name, "Field is not accepted");
        }

        public Map<String, String> rejectedFields() {
            return rejectedFields;
        }
    }

    public static class LookupRequest {
        private String kind;
        private String value;
        private final Map<String, String> rejectedFields = new LinkedHashMap<>();

        public String getKind() {
            return kind;
        }

        public String getValue() {
            return value;
        }

        @JsonSetter("kind")
        public void setKind(JsonNode node) {
            if (node != null && node.isString()) kind = node.stringValue();
            else rejectedFields.put("kind", "Kind must be USERNAME or USER_CODE");
        }

        @JsonSetter("value")
        public void setValue(JsonNode node) {
            if (node != null && node.isString()) value = node.stringValue();
            else rejectedFields.put("value", "Value must be a string");
        }

        @JsonAnySetter
        public void rejectField(String name, Object ignored) {
            rejectedFields.put(name, "Field is not accepted");
        }

        public Map<String, String> rejectedFields() {
            return rejectedFields;
        }
    }
}

-- Optional Groups identity. No rows are backfilled: existing users stay inactive for Groups until they activate.
CREATE TABLE group_identities (
    user_id BIGINT NOT NULL PRIMARY KEY,
    username VARCHAR(30) NOT NULL,
    user_code CHAR(27) NOT NULL,
    activated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_identity_username UNIQUE (username),
    CONSTRAINT uk_group_identity_user_code UNIQUE (user_code),
    CONSTRAINT fk_group_identity_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT chk_group_identity_username CHECK (REGEXP_LIKE(username, '^[a-z][a-z0-9_]{2,29}$', 'c')),
    CONSTRAINT chk_group_identity_user_code CHECK (REGEXP_LIKE(user_code, '^U[0-9A-HJKMNP-TV-Z]{26}$', 'c'))
);

-- Per-user fixed-window counters for identity activation attempts and exact lookups.
CREATE TABLE group_identity_rate_limits (
    user_id BIGINT NOT NULL,
    scope VARCHAR(20) NOT NULL,
    window_started_at TIMESTAMP(6) NOT NULL,
    request_count INT NOT NULL,
    PRIMARY KEY (user_id, scope),
    CONSTRAINT fk_group_identity_rate_limit_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT chk_group_identity_rate_limit_scope CHECK (scope IN ('ACTIVATION', 'LOOKUP')),
    CONSTRAINT chk_group_identity_rate_limit_count CHECK (request_count >= 0)
);

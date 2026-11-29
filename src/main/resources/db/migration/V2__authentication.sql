CREATE TABLE users (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mobile_number VARCHAR(16) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    mobile_verified BOOLEAN NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_users_mobile UNIQUE (mobile_number)
);

CREATE TABLE pending_registrations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mobile_number VARCHAR(16) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_pending_mobile UNIQUE (mobile_number)
);

CREATE TABLE otp_verifications (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mobile_number VARCHAR(16) NOT NULL,
    purpose VARCHAR(30) NOT NULL,
    otp_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    consumed BOOLEAN NOT NULL,
    attempts INT NOT NULL,
    last_sent_at TIMESTAMP(6) NOT NULL,
    window_started_at TIMESTAMP(6) NOT NULL,
    requests_in_window INT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_otp_mobile_purpose UNIQUE (mobile_number, purpose)
);
CREATE INDEX idx_otp_expiry ON otp_verifications (expires_at);

CREATE TABLE refresh_tokens (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    revoked BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    revoked_at TIMESTAMP(6),
    CONSTRAINT uk_refresh_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_user FOREIGN KEY (user_id) REFERENCES users (id)
);
CREATE INDEX idx_refresh_user ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_expiry ON refresh_tokens (expires_at);

CREATE TABLE categories (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    type VARCHAR(20) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_category_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uk_category_user_name_type UNIQUE (user_id, name, type)
);
CREATE INDEX idx_category_user ON categories (user_id);
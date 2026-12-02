ALTER TABLE users ADD COLUMN authentication_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE users ADD CONSTRAINT chk_users_authentication_version CHECK (authentication_version >= 0);

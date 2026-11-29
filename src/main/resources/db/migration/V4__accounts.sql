CREATE TABLE accounts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    name_key VARCHAR(64) NOT NULL,
    account_group VARCHAR(20) NOT NULL,
    account_type VARCHAR(20),
    opening_balance DECIMAL(19, 2) NOT NULL,
    description VARCHAR(500),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_accounts_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uk_accounts_owner_group_name UNIQUE (user_id, account_group, name_key),
    CONSTRAINT chk_accounts_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT chk_accounts_type CHECK (
        (account_group = 'MONEY' AND account_type IS NOT NULL AND account_type IN ('CASH', 'BANK', 'WALLET', 'OTHER'))
        OR (account_group IN ('PERSON', 'CUSTOM') AND account_type IS NULL)
    ),
    CONSTRAINT chk_accounts_balance CHECK (
        account_group = 'PERSON' OR (account_group = 'MONEY' AND opening_balance >= 0)
        OR (account_group = 'CUSTOM' AND opening_balance = 0)
    )
);
CREATE INDEX idx_accounts_owner_status ON accounts (user_id, status);
CREATE INDEX idx_accounts_owner_group_type ON accounts (user_id, account_group, account_type);
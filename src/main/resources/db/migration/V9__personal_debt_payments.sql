ALTER TABLE financial_transactions DROP CONSTRAINT chk_transaction_type;
ALTER TABLE financial_transactions ADD CONSTRAINT chk_transaction_type CHECK (
    type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER', 'REPAYMENT_RECEIVED', 'REPAYMENT_MADE', 'ON_BEHALF',
             'DEBT_PAYMENT')
);

ALTER TABLE personal_debt_events DROP CONSTRAINT chk_personal_debt_event_kind;
ALTER TABLE personal_debt_events ADD CONSTRAINT chk_personal_debt_event_kind CHECK (
    event_kind IN ('ORIGIN', 'CORRECTION_ADJUSTMENT', 'REVERSAL_ADJUSTMENT', 'PAYMENT')
);
ALTER TABLE personal_debt_events ADD CONSTRAINT uk_personal_debt_event_id_user UNIQUE (id, user_id);

CREATE TABLE personal_debt_payments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    origin_id BIGINT NOT NULL,
    event_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    money_account_id BIGINT NOT NULL,
    direction VARCHAR(20) NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    transaction_date DATE NOT NULL,
    description VARCHAR(500) NULL,
    position_revision INT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_debt_payment_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_personal_debt_payment_transaction UNIQUE (transaction_id),
    CONSTRAINT uk_personal_debt_payment_event UNIQUE (event_id),
    CONSTRAINT fk_personal_debt_payment_origin FOREIGN KEY (origin_id, user_id)
        REFERENCES personal_debt_origins (id, user_id),
    CONSTRAINT fk_personal_debt_payment_event FOREIGN KEY (event_id, user_id)
        REFERENCES personal_debt_events (id, user_id),
    CONSTRAINT fk_personal_debt_payment_transaction FOREIGN KEY (transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT fk_personal_debt_payment_money FOREIGN KEY (money_account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT chk_personal_debt_payment_direction CHECK (direction IN ('RECEIVED', 'MADE')),
    CONSTRAINT chk_personal_debt_payment_amount CHECK (amount > 0),
    CONSTRAINT chk_personal_debt_payment_revision CHECK (position_revision > 0)
);
CREATE INDEX idx_personal_debt_payment_origin ON personal_debt_payments (user_id, origin_id, id);

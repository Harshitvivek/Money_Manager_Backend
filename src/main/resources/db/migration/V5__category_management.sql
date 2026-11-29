ALTER TABLE categories ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE';
ALTER TABLE categories ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
UPDATE categories SET updated_at = created_at;
ALTER TABLE categories ADD CONSTRAINT chk_category_type CHECK (type IN ('EXPENSE', 'INCOME'));
ALTER TABLE categories ADD CONSTRAINT chk_category_status CHECK (status IN ('ACTIVE', 'INACTIVE'));
CREATE INDEX idx_category_owner_type_status ON categories (user_id, type, status);
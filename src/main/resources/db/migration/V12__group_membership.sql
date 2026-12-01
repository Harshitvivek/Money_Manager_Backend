-- Groups, stable memberships, group categories, targeted invitations, hashed invite links and an append-only audit.
-- Nothing is backfilled and no row is ever hard-deleted by the application. Guard columns are nullable markers whose
-- consistency is enforced by CHECK constraints, so a plain unique index can enforce "at most one" rules on MySQL and H2.
CREATE TABLE expense_groups (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500) NULL,
    group_type VARCHAR(20) NOT NULL,
    currency CHAR(3) NOT NULL,
    status VARCHAR(10) NOT NULL,
    revision BIGINT NOT NULL,
    created_by_user_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    archived_at TIMESTAMP(6) NULL,
    CONSTRAINT fk_expense_group_creator FOREIGN KEY (created_by_user_id) REFERENCES group_identities (user_id),
    CONSTRAINT chk_expense_group_type CHECK (group_type IN ('SHARED_EXPENSES', 'BUSINESS_EXPENSES')),
    CONSTRAINT chk_expense_group_currency CHECK (currency = 'INR'),
    CONSTRAINT chk_expense_group_status CHECK ((status = 'ACTIVE' AND archived_at IS NULL)
        OR (status = 'ARCHIVED' AND archived_at IS NOT NULL)),
    CONSTRAINT chk_expense_group_revision CHECK (revision >= 0)
);

-- One stable row per (group, user); leaving/removal/readmission update this head and append audit events.
CREATE TABLE group_memberships (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    role VARCHAR(10) NOT NULL,
    status VARCHAR(10) NOT NULL,
    owner_guard SMALLINT NULL,
    revision BIGINT NOT NULL,
    first_joined_at TIMESTAMP(6) NOT NULL,
    joined_at TIMESTAMP(6) NOT NULL,
    left_at TIMESTAMP(6) NULL,
    CONSTRAINT uk_group_membership_user UNIQUE (group_id, user_id),
    CONSTRAINT uk_group_membership_id_group UNIQUE (id, group_id),
    CONSTRAINT uk_group_membership_owner UNIQUE (group_id, owner_guard),
    CONSTRAINT fk_group_membership_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_membership_identity FOREIGN KEY (user_id) REFERENCES group_identities (user_id),
    CONSTRAINT chk_group_membership_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER')),
    CONSTRAINT chk_group_membership_status CHECK ((status = 'ACTIVE' AND left_at IS NULL)
        OR (status IN ('LEFT', 'REMOVED') AND left_at IS NOT NULL)),
    CONSTRAINT chk_group_membership_owner CHECK ((role = 'OWNER' AND status = 'ACTIVE' AND COALESCE(owner_guard, 0) = 1)
        OR (role <> 'OWNER' AND owner_guard IS NULL)),
    CONSTRAINT chk_group_membership_revision CHECK (revision >= 0)
);

CREATE TABLE group_categories (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    name_key CHAR(64) NOT NULL,
    status VARCHAR(10) NOT NULL,
    revision BIGINT NOT NULL,
    created_by_membership_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_category_name UNIQUE (group_id, name_key),
    CONSTRAINT uk_group_category_id_group UNIQUE (id, group_id),
    CONSTRAINT fk_group_category_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_category_creator FOREIGN KEY (created_by_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_category_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    CONSTRAINT chk_group_category_revision CHECK (revision >= 0)
);

-- At most one PENDING invitation per (group, target): pending_guard is 1 only while PENDING.
-- COALESCE keeps a NULL guard from making the CHECK UNKNOWN (which would pass).
CREATE TABLE group_invitations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    inviter_membership_id BIGINT NOT NULL,
    target_user_id BIGINT NOT NULL,
    status VARCHAR(10) NOT NULL,
    pending_guard SMALLINT NULL,
    revision BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    responded_at TIMESTAMP(6) NULL,
    CONSTRAINT uk_group_invitation_pending UNIQUE (group_id, target_user_id, pending_guard),
    CONSTRAINT fk_group_invitation_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_invitation_inviter FOREIGN KEY (inviter_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_invitation_target FOREIGN KEY (target_user_id) REFERENCES group_identities (user_id),
    CONSTRAINT chk_group_invitation_status CHECK ((status = 'PENDING' AND COALESCE(pending_guard, 0) = 1 AND responded_at IS NULL)
        OR (status IN ('ACCEPTED', 'DECLINED', 'REVOKED', 'EXPIRED') AND pending_guard IS NULL
            AND responded_at IS NOT NULL)),
    CONSTRAINT chk_group_invitation_expiry CHECK (expires_at > created_at),
    CONSTRAINT chk_group_invitation_revision CHECK (revision >= 0)
);

-- Only the SHA-256 hash of the random link code is stored; the plaintext is returned once at creation.
CREATE TABLE group_invite_links (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    creator_membership_id BIGINT NOT NULL,
    client_request_id CHAR(36) NOT NULL,
    code_hash CHAR(64) NOT NULL,
    status VARCHAR(10) NOT NULL,
    revision BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    revoked_at TIMESTAMP(6) NULL,
    CONSTRAINT uk_group_invite_link_code UNIQUE (code_hash),
    CONSTRAINT uk_group_invite_link_request UNIQUE (creator_membership_id, client_request_id),
    CONSTRAINT fk_group_invite_link_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_invite_link_creator FOREIGN KEY (creator_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_invite_link_status CHECK ((status = 'ACTIVE' AND revoked_at IS NULL)
        OR (status = 'REVOKED' AND revoked_at IS NOT NULL)),
    CONSTRAINT chk_group_invite_link_hash CHECK (REGEXP_LIKE(code_hash, '^[0-9a-f]{64}$', 'c')),
    CONSTRAINT chk_group_invite_link_expiry CHECK (expires_at > created_at),
    CONSTRAINT chk_group_invite_link_revision CHECK (revision >= 0)
);

-- Append-only lifecycle audit. Every membership, role, invitation, link, category and group-state change adds a row.
CREATE TABLE group_audit_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    event_type VARCHAR(30) NOT NULL,
    actor_user_id BIGINT NOT NULL,
    subject_membership_id BIGINT NULL,
    invitation_id BIGINT NULL,
    invite_link_id BIGINT NULL,
    category_id BIGINT NULL,
    previous_role VARCHAR(10) NULL,
    new_role VARCHAR(10) NULL,
    previous_status VARCHAR(10) NULL,
    new_status VARCHAR(10) NULL,
    group_revision BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_group_audit_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_audit_actor FOREIGN KEY (actor_user_id) REFERENCES group_identities (user_id),
    CONSTRAINT fk_group_audit_subject FOREIGN KEY (subject_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_audit_invitation FOREIGN KEY (invitation_id) REFERENCES group_invitations (id),
    CONSTRAINT fk_group_audit_link FOREIGN KEY (invite_link_id) REFERENCES group_invite_links (id),
    CONSTRAINT fk_group_audit_category FOREIGN KEY (category_id, group_id) REFERENCES group_categories (id, group_id),
    CONSTRAINT chk_group_audit_type CHECK (event_type IN ('GROUP_CREATED', 'GROUP_UPDATED', 'GROUP_ARCHIVED',
        'GROUP_RESTORED', 'MEMBER_JOINED', 'MEMBER_REJOINED', 'MEMBER_LEFT', 'MEMBER_REMOVED', 'ROLE_CHANGED',
        'OWNERSHIP_TRANSFERRED', 'INVITATION_CREATED', 'INVITATION_ACCEPTED', 'INVITATION_DECLINED',
        'INVITATION_REVOKED', 'INVITATION_EXPIRED', 'LINK_CREATED', 'LINK_REVOKED', 'CATEGORY_CREATED',
        'CATEGORY_UPDATED')),
    CONSTRAINT chk_group_audit_revision CHECK (group_revision >= 0)
);

CREATE INDEX idx_group_membership_user ON group_memberships (user_id, id);
CREATE INDEX idx_group_invitation_target ON group_invitations (target_user_id, id);
CREATE INDEX idx_group_audit_group ON group_audit_events (group_id, id);

-- Invite-link preview/acceptance gets its own per-user rate-limit window.
ALTER TABLE group_identity_rate_limits DROP CONSTRAINT chk_group_identity_rate_limit_scope;
ALTER TABLE group_identity_rate_limits ADD CONSTRAINT chk_group_identity_rate_limit_scope
    CHECK (scope IN ('ACTIVATION', 'LOOKUP', 'INVITE_LINK'));

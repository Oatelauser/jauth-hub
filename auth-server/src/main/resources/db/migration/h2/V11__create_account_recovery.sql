create table jauth_password_reset (
    account_id varchar(36) primary key references jauth_local_account (id) on delete cascade,
    token_digest varchar(64) not null unique,
    security_version bigint not null,
    issued_at timestamp with time zone not null,
    expires_at timestamp with time zone not null
);

create table jauth_admin_recovery_receipt (
    recovery_id varchar(36) primary key,
    consumed_at timestamp with time zone not null default current_timestamp
);

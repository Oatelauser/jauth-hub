create table jauth_mfa_credential (
    account_id varchar(36) primary key references jauth_local_account (id) on delete cascade,
    encrypted_secret varchar(128) not null,
    last_accepted_step bigint not null check (last_accepted_step >= 0)
);

create table jauth_mfa_recovery_code (
    account_id varchar(36) not null references jauth_mfa_credential (account_id) on delete cascade,
    code_digest varchar(64) not null,
    primary key (account_id, code_digest)
);

create table jauth_mfa_attempt (
    account_id varchar(36) primary key references jauth_local_account (id) on delete cascade,
    window_number bigint not null,
    attempt_count integer not null check (attempt_count > 0)
);

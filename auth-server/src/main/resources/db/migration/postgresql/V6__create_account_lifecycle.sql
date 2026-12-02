alter table jauth_local_account add column is_admin boolean not null default false;
alter table jauth_local_account add column security_version bigint not null default 0;

create table jauth_admin_bootstrap (
    marker_id integer primary key check (marker_id = 1),
    account_id varchar(36)
);
insert into jauth_admin_bootstrap (marker_id) values (1);

create table jauth_security_audit (
    event_id varchar(36) primary key,
    event_type varchar(96) not null,
    actor_account_id varchar(36),
    target_account_id varchar(36),
    occurred_at timestamp with time zone not null default current_timestamp
);
create index jauth_security_audit_occurred_idx on jauth_security_audit (occurred_at);

create table jauth_registration_pending (
    token_digest varchar(64) primary key,
    email varchar(254) not null,
    username varchar(96) not null,
    password_hash varchar(128) not null,
    browser_digest varchar(64) not null,
    expires_at timestamp with time zone not null
);
create index jauth_registration_pending_expiry_idx on jauth_registration_pending (expires_at);

create table jauth_registration_mail_cooldown (
    email varchar(254) primary key,
    requested_at timestamp with time zone not null
);
create index jauth_registration_mail_cooldown_idx on jauth_registration_mail_cooldown (requested_at);

create table jauth_external_signup_pending (
    confirmation_id varchar(36) primary key,
    token_digest varchar(64) not null unique,
    browser_digest varchar(64) not null,
    username varchar(96) not null,
    email varchar(254) not null,
    expires_at timestamp with time zone not null,
    delivered boolean not null default false
);

create index jauth_external_signup_expiry_idx on jauth_external_signup_pending (expires_at);

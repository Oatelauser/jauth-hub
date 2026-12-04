create table jauth_host_account (
    local_account_id varchar(36) primary key references jauth_local_account (id),
    host_account_id varchar(128) not null unique,
    host_revision bigint not null check (host_revision >= 0),
    host_enabled boolean not null
);

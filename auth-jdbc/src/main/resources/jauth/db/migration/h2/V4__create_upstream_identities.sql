alter table jauth_local_account alter column password_hash drop not null;
alter table jauth_local_account add column verified_email varchar(254);
alter table jauth_local_account add constraint uk_jauth_local_account_verified_email unique (verified_email);
alter table jauth_local_account add constraint ck_jauth_local_account_verified_email
    check (verified_email = lower(verified_email));

create table jauth_upstream_identity (
    provider_id varchar(64) not null,
    issuer varchar(256) not null,
    subject varchar(255) not null,
    local_account_id varchar(36) not null,
    primary key (provider_id, issuer, subject),
    constraint uk_jauth_upstream_identity_account_provider unique (local_account_id, provider_id),
    constraint fk_jauth_upstream_identity_account foreign key (local_account_id)
        references jauth_local_account (id) on delete cascade
);

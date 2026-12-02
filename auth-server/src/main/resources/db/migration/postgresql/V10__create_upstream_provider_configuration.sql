create table jauth_upstream_provider (
    provider_id varchar(64) primary key,
    provider_kind varchar(12) not null check (provider_kind in ('GITHUB', 'GOOGLE', 'OIDC')),
    display_name varchar(120) not null,
    issuer varchar(256) not null,
    client_id varchar(512) not null,
    sealed_client_secret varchar(4096) not null,
    authorization_uri varchar(2048) not null,
    token_uri varchar(2048) not null,
    jwk_set_uri varchar(2048),
    user_info_uri varchar(2048),
    client_secret_post boolean not null,
    enabled boolean not null,
    trust_verified_email boolean not null,
    configuration_version bigint not null default 1 check (configuration_version > 0),
    updated_at timestamp with time zone not null default current_timestamp,
    check ((provider_kind = 'GITHUB' and provider_id = 'github')
        or (provider_kind = 'GOOGLE' and provider_id = 'google')
        or (provider_kind = 'OIDC' and provider_id like 'oidc-%'))
);

alter table jauth_security_audit add column provider_id varchar(64);

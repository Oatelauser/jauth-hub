alter table jauth_local_account add column is_developer boolean not null default false;

create table jauth_api_resource (
    id varchar(100) primary key,
    resource_name varchar(120) not null,
    introspection_client_id varchar(100) unique,
    introspection_secret_hash varchar(128),
    enabled boolean not null default true,
    check ((introspection_client_id is null) = (introspection_secret_hash is null))
);

insert into jauth_api_resource (id, resource_name) values ('userinfo', '用户身份资料');

create table jauth_oauth_scope (
    scope_id varchar(100) primary key,
    resource_id varchar(100) references jauth_api_resource (id),
    display_name varchar(120) not null,
    description varchar(500) not null,
    enabled boolean not null default true,
    security_version bigint not null default 0
);

insert into jauth_oauth_scope (scope_id, resource_id, display_name, description) values
    ('openid', null, '登录身份', '使用本认证中心的账号登录。'),
    ('profile', 'userinfo', '基本资料', '访问你授权共享的基本资料。'),
    ('email', 'userinfo', '邮箱地址', '访问你授权共享的邮箱地址和验证状态。');

create table jauth_oauth_client (
    id varchar(36) primary key,
    client_id varchar(100) not null unique,
    owner_id varchar(36) not null references jauth_local_account (id),
    client_name varchar(120) not null,
    client_kind varchar(16) not null check (client_kind in ('PUBLIC', 'CONFIDENTIAL')),
    resource_id varchar(100) not null references jauth_api_resource (id),
    enabled boolean not null default true,
    security_version bigint not null default 0
);
create index jauth_oauth_client_owner_idx on jauth_oauth_client (owner_id);

create table jauth_oauth_redirect (
    client_id varchar(36) not null references jauth_oauth_client (id) on delete cascade,
    redirect_uri varchar(2048) not null,
    browser_origin varchar(512) not null,
    primary key (client_id, redirect_uri)
);
create index jauth_oauth_redirect_origin_idx on jauth_oauth_redirect (browser_origin);

create table jauth_oauth_client_scope (
    client_id varchar(36) not null references jauth_oauth_client (id) on delete cascade,
    scope_id varchar(100) not null references jauth_oauth_scope (scope_id),
    primary key (client_id, scope_id)
);
create index jauth_oauth_scope_client_idx on jauth_oauth_client_scope (scope_id);

create table jauth_oauth_client_credential (
    client_id varchar(36) not null references jauth_oauth_client (id) on delete cascade,
    slot varchar(12) not null check (slot in ('current', 'previous')),
    secret_hash varchar(128) not null,
    issued_at timestamp with time zone not null,
    expires_at timestamp with time zone,
    check ((slot = 'current' and expires_at is null) or (slot = 'previous' and expires_at is not null)),
    primary key (client_id, slot)
);

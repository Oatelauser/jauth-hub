alter table oauth2_authorization alter column refresh_token_value set data type varchar(128);
alter table oauth2_authorization add column jauth_family_expires_at timestamp with time zone;
alter table oauth2_authorization add column jauth_family_revoked_at timestamp with time zone;
alter table oauth2_authorization add column jauth_parent_authorization_id varchar(100)
    references oauth2_authorization(id) on delete cascade;

create unique index oauth2_refresh_idx on oauth2_authorization(refresh_token_value);
create index jauth_authorization_parent_idx on oauth2_authorization(jauth_parent_authorization_id);
create index jauth_authorization_owner_idx on oauth2_authorization(principal_name, registered_client_id);

create table jauth_spent_refresh (
    token_digest varchar(128) primary key,
    authorization_id varchar(100) not null references oauth2_authorization(id) on delete cascade
);
create index jauth_spent_refresh_family_idx on jauth_spent_refresh(authorization_id);

alter table jauth_local_account add column host_password_managed boolean not null default false;

alter table jauth_local_account add constraint ck_jauth_host_managed_password
    check (not host_password_managed or password_hash is null);

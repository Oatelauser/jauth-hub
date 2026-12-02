alter table jauth_local_account add column deletion_requested_at timestamp with time zone;
alter table jauth_local_account add column deletion_started_at timestamp with time zone;
alter table jauth_local_account add column deleted_at timestamp with time zone;

alter table jauth_local_account add constraint ck_jauth_account_deletion
    check (
        (deletion_started_at is null or (deletion_requested_at is not null and enabled = false))
        and (deleted_at is null or (
            deletion_started_at is not null
            and password_hash is null
            and verified_email is null
            and is_admin = false
            and is_developer = false
            and username = concat('~deleted:', id)
        ))
    );

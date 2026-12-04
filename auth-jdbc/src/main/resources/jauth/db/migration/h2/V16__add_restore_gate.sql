create table jauth_restore_control (
    marker_id integer primary key check (marker_id = 1),
    restore_id varchar(36),
    snapshot_ref varchar(120),
    prepared_at timestamp with time zone,
    reconciled_at timestamp with time zone,
    review_ref varchar(120),
    check ((restore_id is null) = (prepared_at is null)),
    check ((restore_id is null) = (snapshot_ref is null)),
    check ((reconciled_at is null) = (review_ref is null)),
    check (reconciled_at is null or restore_id is not null)
);
insert into jauth_restore_control (marker_id) values (1);

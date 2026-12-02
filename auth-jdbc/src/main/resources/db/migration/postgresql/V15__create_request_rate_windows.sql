create table jauth_rate_window (
    bucket_digest varchar(64) not null,
    window_number bigint not null,
    request_count integer not null check (request_count > 0),
    primary key (bucket_digest, window_number)
);
create index jauth_rate_window_expiry_idx on jauth_rate_window (window_number);

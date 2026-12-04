create table jauth_signing_key (
    kid varchar(43) primary key,
    public_jwk text not null,
    file_name varchar(128) not null,
    published_at timestamp with time zone not null,
    verification_until timestamp with time zone,
    compromised boolean not null default false
);

create table jauth_signing_control (
    marker_id integer primary key check (marker_id = 1),
    active_kid varchar(43) references jauth_signing_key (kid),
    activated_at timestamp with time zone,
    staged_kid varchar(43) references jauth_signing_key (kid),
    check ((active_kid is null) = (activated_at is null))
);
insert into jauth_signing_control (marker_id) values (1);

create table jauth_signing_operation (
    operation_id varchar(36) primary key,
    applied_at timestamp with time zone not null default current_timestamp
);

alter table jauth_security_audit add column signing_kid varchar(43);

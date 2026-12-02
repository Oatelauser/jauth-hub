create table jauth_local_account (
    id varchar(36) primary key,
    username varchar(96) not null unique,
    password_hash varchar(128) not null,
    enabled boolean not null
);

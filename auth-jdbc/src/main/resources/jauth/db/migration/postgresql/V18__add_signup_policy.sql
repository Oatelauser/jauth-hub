create table jauth_signup_policy (
    marker_id integer primary key check (marker_id = 1),
    local_enabled boolean not null,
    external_enabled boolean not null,
    policy_version bigint not null
);

insert into jauth_signup_policy (marker_id, local_enabled, external_enabled, policy_version)
values (1, false, false, 0);

alter table jauth_security_audit add column peer_ip varchar(45);
alter table jauth_security_audit add column user_agent varchar(64);

create index jauth_audit_page_idx on jauth_security_audit (occurred_at desc, event_id desc);
create index jauth_audit_event_idx on jauth_security_audit (event_type, occurred_at desc, event_id desc);
create index jauth_audit_actor_idx on jauth_security_audit (actor_account_id, occurred_at desc, event_id desc);
create index jauth_audit_target_idx on jauth_security_audit (target_account_id, occurred_at desc, event_id desc);

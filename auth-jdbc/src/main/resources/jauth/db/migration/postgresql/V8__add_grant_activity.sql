alter table oauth2_authorization_consent add column jauth_last_used_at timestamp with time zone;
alter table jauth_security_audit add column registered_client_id varchar(100);

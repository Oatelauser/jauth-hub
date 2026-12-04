-- Keep the random request identifier even when account deletion scrubs the host binding.
alter table jauth_local_account add column host_provision_request_id uuid unique;

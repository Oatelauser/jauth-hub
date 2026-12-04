-- Spring persists consent with a SCOPE_ prefix per scope and keeps historical approvals.
alter table oauth2_authorization_consent alter column authorities set data type text;

-- Re-read the authority from the exact URI because the old origin omitted port 80 even for mixed-case HTTPS.
update jauth_oauth_redirect
set browser_origin = regexp_replace(
    regexp_replace(lower(regexp_substr(redirect_uri, '^[A-Za-z]+://[^/?#]+')), ':0+(?=[1-9][0-9]*$)', ':'),
    case when lower(browser_origin) like 'https://%' then ':(443)?$' else ':(80)?$' end, '')
where browser_origin <> lower(browser_origin);

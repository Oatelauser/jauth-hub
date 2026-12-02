#!/usr/bin/env bash
set -euo pipefail

repository=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
engine=${CONTAINER_ENGINE:-docker}
nginx=${NGINX_BIN:-nginx}

fail() {
    printf '%s\n' "$1" >&2
    exit 1
}

[[ $# -eq 2 ]] || fail 'Usage: bash scripts/smoke-jvm-package.sh VERSION ARTIFACT_DIRECTORY'
version=$1
artifacts=$(cd -- "$2" && pwd)
[[ $version =~ ^[0-9A-Za-z][0-9A-Za-z_.-]{0,63}$ ]] || fail 'Invalid artifact version.'
[[ $engine == docker || $engine == podman ]] || fail 'CONTAINER_ENGINE must be docker or podman.'
command -v "$nginx" >/dev/null || fail 'Nginx is required for this smoke test.'

name=jauth-hub-$version
tag=localhost/jauth-hub:$version
(cd -- "$artifacts" && sha256sum --check --strict SHA256SUMS)
gzip -dc -- "$artifacts/$name-linux-amd64-image.tar.gz" | "$engine" load
[[ $("$engine" image inspect --format '{{.Os}}/{{.Architecture}} {{.Config.User}}' "$tag") == 'linux/amd64 10001:10001' ]] || \
    fail 'Expected a linux/amd64 image using UID/GID 10001.'

scratch=$(mktemp -d)
container=
nginx_pid=
stop_proxy() {
    if [[ -n $nginx_pid ]]; then
        kill "$nginx_pid" 2>/dev/null || true
        wait "$nginx_pid" 2>/dev/null || true
        nginx_pid=
    fi
}

cleanup() {
    stop_proxy
    if [[ -n $container ]]; then
        "$engine" rm -f "$container" >/dev/null || true
    fi
    rm -rf -- "$scratch"
}
trap cleanup EXIT

mkdir -- "$scratch/frontend"
tar -xzf "$artifacts/$name-frontend.tar.gz" -C "$scratch/frontend"
# The temporary parent stays private on the host. The mounted children are readable by container UID 10001.
install -d -m 0777 -- "$scratch/data"
install -d -m 0755 -- "$scratch/keys"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$scratch/keys/signing.pem" 2>/dev/null
openssl rand -base64 32 > "$scratch/keys/mfa.base64"
chmod 0644 -- "$scratch/keys/signing.pem" "$scratch/keys/mfa.base64"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj /CN=localhost \
    -addext subjectAltName=DNS:localhost -keyout "$scratch/tls.key" -out "$scratch/tls.crt" 2>/dev/null

issuer=https://localhost:18443
start_auth() {
    container=$("$engine" run --detach --pull never --read-only --tmpfs /tmp:rw,nosuid,nodev,mode=1777 \
        --cap-drop ALL --security-opt no-new-privileges --publish 127.0.0.1::8080 \
        --env "JAUTH_ISSUER=$issuer" --env JAUTH_ACCOUNT_MAIL_POLICY=no-mail \
        --env JAUTH_SIGNING_KEY_FILE=/run/jauth/keys/signing.pem \
        --env JAUTH_MFA_KEY_FILE=/run/jauth/keys/mfa.base64 \
        --mount "type=bind,source=$scratch/data,target=/var/lib/jauth" \
        --mount "type=bind,source=$scratch/keys,target=/run/jauth/keys,readonly" "$tag")
    backend=$("$engine" port "$container" 8080/tcp)
    [[ $backend =~ ^127\.0\.0\.1:[0-9]+$ ]] || fail 'Expected a loopback-only container endpoint.'
    for ((attempt = 0; attempt < 45; attempt++)); do
        if curl --noproxy '*' --fail --silent --max-time 2 "http://$backend/actuator/health/readiness" >/dev/null; then
            return
        fi
        sleep 1
    done
    fail 'The Java container did not become ready.'
}
start_auth
java_runtime=$("$engine" exec "$container" java --version)
[[ $java_runtime =~ ^openjdk[[:space:]]25([.[:space:]]|$) ]] || fail 'Expected a Java 25 runtime.'
printf '%s\n' "$java_runtime"
"$engine" exec "$container" /bin/sh -c '. /etc/os-release; [ "$ID" = ubuntu ] && [ "$VERSION_ID" = 24.04 ] && [ "$(id -u)" = 10001 ]' || \
    fail 'Expected Ubuntu 24.04 and an unprivileged JVM process.'
[[ -s $scratch/data/jauth.mv.db ]] || fail 'The mounted H2 data file is missing.'

cat > "$scratch/nginx.conf" <<EOF
pid "$scratch/nginx.pid";
error_log stderr;
events {}
http {
    access_log off;
    types {
        text/html html;
        text/css css;
        application/javascript js;
        image/webp webp;
    }
    client_body_temp_path "$scratch/body";
    proxy_temp_path "$scratch/proxy";
    fastcgi_temp_path "$scratch/fastcgi";
    uwsgi_temp_path "$scratch/uwsgi";
    scgi_temp_path "$scratch/scgi";
    server {
        listen 127.0.0.1:18443 ssl;
        server_name localhost;
        ssl_certificate "$scratch/tls.crt";
        ssl_certificate_key "$scratch/tls.key";
        include "$scratch/locations.conf";
    }
}
EOF

start_proxy() {
    sed -e "s|^root /srv/jauth/frontend;|root \"$scratch/frontend\";|" \
        -e "s|http://127.0.0.1:8080;|http://$backend;|g" \
        "$repository/deploy/nginx/jauth-locations.conf" > "$scratch/locations.conf"
    "$nginx" -p "$scratch/" -c "$scratch/nginx.conf" -t
    "$nginx" -p "$scratch/" -c "$scratch/nginx.conf" -g 'daemon off; master_process off;' &
    nginx_pid=$!
}
start_proxy

https=(curl --noproxy '*' --cacert "$scratch/tls.crt" --resolve localhost:18443:127.0.0.1 --fail --silent --show-error)
"${https[@]}" --retry 5 --retry-connrefused --retry-delay 1 "$issuer/login" | cmp -- "$scratch/frontend/index.html"
asset=$(find "$scratch/frontend/assets" -type f -name '*.js' -print -quit)
[[ -n $asset ]] || fail 'Expected an executable frontend JavaScript asset.'
"${https[@]}" -D "$scratch/asset-headers" "$issuer${asset#"$scratch/frontend"}" | cmp -- "$asset"
grep -Eiq '^content-type: application/javascript' "$scratch/asset-headers" || fail 'Unexpected JavaScript MIME type.'
"${https[@]}" "$issuer/actuator/health/liveness" > /dev/null
"${https[@]}" "$issuer/.well-known/openid-configuration" | python3 -c \
    'import json, sys; assert json.load(sys.stdin)["issuer"] == sys.argv[1]' "$issuer"
"${https[@]}" "$issuer/oauth2/jwks" > "$scratch/jwks-before.json"
"${https[@]}" -D "$scratch/headers" -c "$scratch/cookies" "$issuer/api/session/csrf" > /dev/null
python3 - "$scratch/headers" <<'PY'
from pathlib import Path
import sys

cookies = [line.lower() for line in Path(sys.argv[1]).read_text().splitlines()
           if line.lower().startswith("set-cookie: __host-jauth-session=")]
assert len(cookies) == 1, "Expected one host-scoped session cookie"
attributes = {part.strip() for part in cookies[0].split(";")[1:]}
assert {"path=/", "secure", "httponly", "samesite=lax"} <= attributes, "Missing session cookie attribute"
assert not any(value.startswith("domain=") for value in attributes), "Session cookie included Domain"
PY

stop_proxy
"$engine" stop "$container" >/dev/null
"$engine" rm "$container" >/dev/null
container=
start_auth
start_proxy
"${https[@]}" --retry 5 --retry-connrefused --retry-delay 1 "$issuer/oauth2/jwks" | cmp -- "$scratch/jwks-before.json"
"${https[@]}" -D "$scratch/restart-headers" -b "$scratch/cookies" "$issuer/api/session/csrf" > /dev/null
if grep -Eiq '^set-cookie: __Host-jauth-session=' "$scratch/restart-headers"; then
    fail 'The existing H2 session was replaced with the container.'
fi
printf 'Linux JVM image, HTTPS routes, session cookie and H2/JWKS continuity across container replacement verified.\n'

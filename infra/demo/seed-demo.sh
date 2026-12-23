#!/usr/bin/env bash
# Creates the demo of a probe installation, or issues its permits of today again (see infra/vps/README.md): the Keycloak
# accounts of the demo system administrator, association administrator, operator, warden and angler, and the synthetic data of demo-data.sql. Run it as root on
# the server. A password is generated when an account is first set up and kept only in $root/demo-accounts.txt (600).
set -euo pipefail
root=${RIBOLOV_ROOT:-/opt/ribolov}
db_container=${DB_CONTAINER:-ribolov-db-1}
keycloak_container=${KEYCLOAK_CONTAINER:-ribolov-keycloak-1}
db_user=${DB_USER:-ribolov_owner}
db_name=${DB_NAME:-ribolov}
realm=${REALM:-ribolov}
# Keycloak as seen from inside its container; the probe server serves it under /auth, the local stack at the root.
keycloak_url=${KEYCLOAK_URL:-http://localhost:8080/auth}
here=$(cd "$(dirname "$0")" && pwd -P)
accounts=$root/demo-accounts.txt
config=/tmp/kcadm-demo.config

kcadm() { docker exec "$keycloak_container" /opt/keycloak/bin/kcadm.sh "$@" --config "$config" < /dev/null; }
forget_login() { docker exec "$keycloak_container" rm -f "$config" < /dev/null || true; }
trap forget_login EXIT

# The Keycloak administrator's password stays inside the container.
docker exec "$keycloak_container" sh -c '/opt/keycloak/bin/kcadm.sh config credentials --config "$1" \
    --server "$2" --realm master \
    --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" > /dev/null' sh "$config" "$keycloak_url" < /dev/null

find_account() { kcadm get users -r "$realm" -q email="$1" -q exact=true --fields id --format csv --noquotes | head -n 1; }

# Prints the Keycloak id of an account with a confirmed address and no pending actions, creating it if needed.
account() {
    local email=$1 first=$2 last=$3 id password
    id=$(find_account "$email")
    if [ -z "$id" ]; then
        kcadm create users -r "$realm" -s username="$email" -s email="$email" -s emailVerified=true -s enabled=true \
            -s firstName="$first" -s lastName="$last" > /dev/null 2>&1
        id=$(find_account "$email")
    fi
    [ -n "$id" ] || { echo "Keycloak account $email was not created" >&2; return 1; }
    if ! grep -q "^$email " "$accounts" 2>/dev/null; then
        password=$(openssl rand -base64 18)
        password=${password//[^A-Za-z0-9]/}
        kcadm set-password -r "$realm" --userid "$id" --new-password "$password" > /dev/null
        (umask 077; echo "$email $password" >> "$accounts")
    fi
    kcadm update "users/$id" -r "$realm" -s 'requiredActions=[]' -s emailVerified=true -s enabled=true > /dev/null
    echo "$id"
}

system_admin=$(account demo.sisadmin@ribolov.local Sis Admin)
admin=$(account demo.admin@ribolov.local Demo Administrator)
operator=$(account demo.operater@ribolov.local Demo Operater)
warden=$(account demo.ribocuvar@ribolov.local Demo Ribočuvar)
angler=$(account demo.ribolovac@ribolov.local Demo Ribolovac)
issuer="$(docker exec "$keycloak_container" printenv KC_HOSTNAME < /dev/null)/realms/$realm"

docker exec -i "$db_container" psql -U "$db_user" -d "$db_name" -v issuer="$issuer" \
    -v system_admin_subject="$system_admin" -v admin_subject="$admin" -v operator_subject="$operator" -v warden_subject="$warden" -v angler_subject="$angler" -f - < "$here/demo-data.sql"
echo
echo "Demo nalozi i lozinke: $accounts"

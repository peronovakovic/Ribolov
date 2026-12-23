#!/usr/bin/env bash
# Installs the release unpacked in the current directory (/opt/ribolov/releases/<label>) and makes it current.
# The first installation needs PUBLIC_HOST, PUBLIC_PORT and WEB_PORT in the environment and writes /opt/ribolov/.env
# with fresh random secrets; later installations keep that file. Secrets are never printed.
set -euo pipefail
root=/opt/ribolov
release=$(pwd -P)
env_file=$root/.env

if [ ! -f "$env_file" ]; then
  : "${PUBLIC_HOST:?First installation needs PUBLIC_HOST}" "${PUBLIC_PORT:?and PUBLIC_PORT}" "${WEB_PORT:?and WEB_PORT}"
  secret() { openssl rand -hex 24; }
  (
    umask 077
    {
      echo "PUBLIC_HOST=$PUBLIC_HOST"
      echo "PUBLIC_PORT=$PUBLIC_PORT"
      echo "WEB_PORT=$WEB_PORT"
      echo "POSTGRES_OWNER_PASSWORD=$(secret)"
      echo "DATABASE_PASSWORD=$(secret)"
      echo "KEYCLOAK_DB_PASSWORD=$(secret)"
      echo "KEYCLOAK_ADMIN_PASSWORD=$(secret)"
      echo "OIDC_WEB_SECRET=$(secret)"
      echo "MAILPIT_PASSWORD=$(secret)"
      echo "INVITATION_SIGNING_KEY=$(openssl rand -base64 32)"
    } > "$env_file.new"
    mv "$env_file.new" "$env_file"
  )
  echo "Created $env_file"
fi

compose() { docker compose --project-directory "$release" -f "$release/compose.yaml" --env-file "$env_file" "$@"; }
# The photos and videos of posts stay between releases.
install -d -m 755 "$root/media"
compose config --quiet
compose pull --quiet
ln -sfn "$release" "$root/current.new"
mv -T "$root/current.new" "$root/current"
compose up -d --remove-orphans
echo "Current release: $(readlink "$root/current")"

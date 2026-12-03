#!/bin/sh
set -eu
umask 077

script_dir=$(dirname -- "$0")
backend_dir=$(CDPATH= cd -- "$script_dir/.." && pwd)
backup_dir=${DUOLEDGER_BACKUP_DIR:-"$backend_dir/backups"}
cd "$backend_dir"
mkdir -p "$backup_dir"
stamp=$(date -u +%Y%m%dT%H%M%SZ)
temporary=$(mktemp "$backup_dir/.duoledger-$stamp.XXXXXX")
trap 'rm -f -- "$temporary"' EXIT
trap 'exit 1' HUP INT TERM

docker compose exec -T postgres sh -ec \
    'exec pg_dump -Fc --no-password --username="$POSTGRES_USER" --dbname="$POSTGRES_DB"' > "$temporary"
mv -- "$temporary" "$backup_dir/duoledger-$stamp.dump"
find "$backup_dir" -maxdepth 1 -type f -name 'duoledger-????????T??????Z.dump' -mtime +13 -delete

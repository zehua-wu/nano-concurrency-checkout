#!/usr/bin/env bash
set -euo pipefail

product_id=${1:-}
uuid_pattern='^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$'
if [[ $# -ne 1 || ! $product_id =~ $uuid_pattern ]]; then
    printf 'Usage: bash scripts/test-checkout-race.sh PRODUCT_UUID\n' >&2
    exit 2
fi

results_dir=$(mktemp -d)
trap 'rm -f -- "$results_dir/a" "$results_dir/b"; rmdir -- "$results_dir"' EXIT

checkout() {
    local user_id=$1
    local body
    printf -v body '{"userId":"%s","productId":"%s","quantity":1}' "$user_id" "$product_id"
    curl --silent --show-error --include --max-time 20 \
        --request POST 'http://localhost:8080/api/checkout' \
        --header 'Content-Type: application/json' \
        --data "$body"
}

checkout '00000000-0000-0000-0000-000000000101' >"$results_dir/a" 2>&1 &
first_pid=$!
checkout '00000000-0000-0000-0000-000000000102' >"$results_dir/b" 2>&1 &
second_pid=$!

status=0
wait "$first_pid" || status=1
wait "$second_pid" || status=1

printf '\n=== User A ===\n'
cat -- "$results_dir/a"
printf '\n\n=== User B ===\n'
cat -- "$results_dir/b"
printf '\n'
exit "$status"

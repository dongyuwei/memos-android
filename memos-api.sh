#!/usr/bin/env bash
# memos API helper for memos 0.29.1 (flat bodies, /api/v1 routes)
# Usage: MEMOS_TOKEN=memos_pat_xxx MEMOS_SERVER=http://host:5230 ./memos-api.sh <create|get|update|delete> [memo_id] [content]
set -euo pipefail

: "${MEMOS_TOKEN:?set MEMOS_TOKEN}"
: "${MEMOS_SERVER:=http://100.101.190.83:5230}"

cmd="${1:?usage: $0 <create|get|update|delete> [memo_id] [content]}"
id="${2:-}"
content="${3:-}"

case "$cmd" in
  create)
    curl -sf -X POST "$MEMOS_SERVER/api/v1/memos" \
      -H "Authorization: Bearer $MEMOS_TOKEN" -H "Content-Type: application/json" \
      -d "$(jq -n --arg c "$content" '{content: $c, visibility: "PRIVATE"}')"
    echo
    ;;
  get)
    curl -sf "$MEMOS_SERVER/api/v1/memos/${id:?memo_id required}" \
      -H "Authorization: Bearer $MEMOS_TOKEN"
    echo
    ;;
  update)
    curl -sf -X PATCH "$MEMOS_SERVER/api/v1/memos/$id" \
      -H "Authorization: Bearer $MEMOS_TOKEN" -H "Content-Type: application/json" \
      -H "X-Update-Mask: content" \
      -d "$(jq -n --arg n "$id" --arg c "$content" '{name: $n, content: $c}')"
    echo
    ;;
  delete)
    curl -sf -X DELETE "$MEMOS_SERVER/api/v1/memos/$id" \
      -H "Authorization: Bearer $MEMOS_TOKEN"
    echo
    ;;
  *)
    echo "unknown command: $cmd" >&2; exit 2
    ;;
esac
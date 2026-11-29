#!/bin/sh
# Serves audiobook folders read-only over WebDAV on the LAN.
# Config: ~/.config/audiobook-share/env (AB_PORT, AB_UPSTREAMS, and optionally AB_USER, AB_PASS)
# With AB_USER empty or unset, anyone on the network can read the share.
set -eu
. "${XDG_CONFIG_HOME:-$HOME/.config}/audiobook-share/env"
export RCLONE_COMBINE_UPSTREAMS="$AB_UPSTREAMS"
if [ -n "${AB_USER:-}" ]; then
  set -- --user "$AB_USER" --pass "$AB_PASS"
fi
exec rclone serve webdav :combine: \
  --addr ":${AB_PORT}" --read-only "$@" \
  --dir-cache-time 1m --log-level NOTICE

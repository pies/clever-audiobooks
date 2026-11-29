#!/bin/sh
# Installs the share as systemd user services. Re-run after editing the units.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cfg="${XDG_CONFIG_HOME:-$HOME/.config}/audiobook-share"
mkdir -p "$cfg" "$HOME/.config/systemd/user"
if [ ! -f "$cfg/env" ]; then
  umask 077
  cat > "$cfg/env" <<CFG
# Leave AB_USER empty for no password; set both to require one.
AB_USER=
AB_PASS=
AB_PORT=8765
# space-separated name=path pairs (paths without spaces)
AB_UPSTREAMS="Audiobooks=$HOME/Media/Audiobooks Libation=$HOME/Music/Libation/Books"
CFG
fi
chmod +x "$here/audiobook-share.sh"
cp "$here"/audiobook-share.service "$here"/audiobook-share-mdns.service "$HOME/.config/systemd/user/"
systemctl --user daemon-reload
systemctl --user enable --now audiobook-share.service audiobook-share-mdns.service

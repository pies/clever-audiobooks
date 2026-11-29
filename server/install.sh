#!/bin/sh
# Installs webdav-share for this user: the script into ~/.local/bin (a copy, so this folder can move
# or go), its systemd user units, and a starting config. Run again after changing the script.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cfg="${XDG_CONFIG_HOME:-$HOME/.config}/webdav-share"
mkdir -p "$HOME/.local/bin" "$HOME/.config/systemd/user" "$cfg"
install -m 755 "$here/webdav-share" "$HOME/.local/bin/webdav-share"
cp "$here/webdav-share.service" "$here/webdav-share-mdns.service" "$HOME/.config/systemd/user/"
if [ ! -f "$cfg/env" ]; then
  umask 077
  cat > "$cfg/env" <<CFG
# space-separated name=path pairs (paths without spaces): the folders to share
SHARE_FOLDERS="Audiobooks=$HOME/Audiobooks"
SHARE_PORT=8765
# SHARE_NAME="Media on $(hostname)"
# Leave SHARE_USER empty for no login; set both to require one.
SHARE_USER=
SHARE_PASS=
CFG
  echo "Edit $cfg/env to choose the folders, then: systemctl --user restart webdav-share"
fi
systemctl --user daemon-reload
systemctl --user enable --now webdav-share.service webdav-share-mdns.service

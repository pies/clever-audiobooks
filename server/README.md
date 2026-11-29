# Sharing books from a computer

The app downloads books from WebDAV shares on the local network. `install.sh` sets one up on a
Linux desktop as two systemd user services:

- `audiobook-share`: `rclone serve webdav`, read-only. No password by default; set `AB_USER` and
  `AB_PASS` to require one.
- `audiobook-share-mdns`: advertises it as `_webdav._tcp` with Avahi, so the app finds it.

Settings are in `~/.config/audiobook-share/env`: `AB_UPSTREAMS` lists the shared folders as
`name=path` pairs.
After editing it: `systemctl --user restart audiobook-share audiobook-share-mdns`.

If a firewall is on, allow the port from the home network, e.g.
`sudo ufw allow from 192.168.1.0/24 to any port 8765 proto tcp`.

# Sharing books from a computer

Clever Audiobooks plays and downloads books from WebDAV shares on the local network. `webdav-share`
is a small, general one: it serves any folders read-only (with `rclone serve webdav`) and announces
them on the network (mDNS, with Avahi), so the app finds the computer by itself. It isn't tied to
the app; file managers can open it too.

On a Linux computer with `rclone` and `avahi-utils`:

```sh
./install.sh
```

This copies the script to `~/.local/bin`, sets up two systemd user services (`webdav-share`, and
`webdav-share-mdns` for the announcement) and writes `~/.config/webdav-share/env`:

- `SHARE_FOLDERS`: the folders, as `name=path` pairs;
- `SHARE_PORT`: 8765 by default;
- `SHARE_NAME`: how it shows on the network ("Media on <computer>");
- `SHARE_USER`, `SHARE_PASS`: a login; without one, anyone on the network can read the share.

After editing it: `systemctl --user restart webdav-share`.

If a firewall is on, let the port in from the home network, e.g.
`sudo ufw allow from 192.168.1.0/24 to any port 8765 proto tcp`.

Windows, macOS and NAS boxes need none of this: the app reads their own file sharing (SMB).

#!/bin/sh
# Installs (or updates) ShieldHero Linux. Run with: sudo ./install.sh
set -e
[ "$(id -u)" = 0 ] || { echo "Run as root: sudo ./install.sh"; exit 1; }
command -v python3 >/dev/null || { echo "python3 is required"; exit 1; }
command -v nft >/dev/null || echo "Warning: nftables (nft) not found; the DNS lock needs it (e.g. sudo apt install nftables)."
command -v openssl >/dev/null || echo "Warning: openssl not found; the browser extension needs it to be signed (e.g. sudo apt install openssl)."
SRC=$(cd "$(dirname "$0")" && pwd)
DEST=/opt/shieldhero

systemctl stop shieldhero-watchdog.timer 2>/dev/null || true
if systemctl is-active --quiet shieldhero.service; then
    if ! systemctl stop shieldhero.service 2>/dev/null; then
        echo "Protection is on, so ShieldHero is locked. Turn it off in the ShieldHero app (typed challenge), then run this again."
        exit 2
    fi
fi
[ -d "$DEST" ] && chattr -R -i "$DEST" 2>/dev/null || true
for f in shieldhero.service shieldhero-watchdog.service shieldhero-watchdog.timer; do
    [ -e /etc/systemd/system/$f ] && chattr -i /etc/systemd/system/$f 2>/dev/null || true
    [ -d /etc/systemd/system/$f.d ] && chattr -R -i /etc/systemd/system/$f.d 2>/dev/null || true
done

for f in /etc/apt/apt.conf.d/05shieldhero /etc/pacman.d/hooks/00-shieldhero.hook; do
    [ -e "$f" ] && chattr -i "$f" 2>/dev/null || true
done

rm -rf "$DEST/extension"
mkdir -p "$DEST/shieldhero" "$DEST/ui" "$DEST/data" /var/lib/shieldhero
cp "$SRC"/shieldhero/*.py "$DEST/shieldhero/"
cp -r "$SRC/extension" "$DEST/extension"
cp "$SRC/ui/index.html" "$SRC/ui/icon.svg" "$DEST/ui/"
cp "$SRC/data/adult-domains.txt" "$SRC/data/adult-keywords.txt" "$SRC/data/whitelist-builtin.txt" "$DEST/data/"
cp "$SRC/uninstall.sh" "$DEST/"
chmod 755 "$DEST/shieldhero/shieldhero.py" "$DEST/uninstall.sh"
chmod 755 /var/lib/shieldhero
cp "$SRC/systemd/shieldhero.service" "$SRC/systemd/shieldhero-watchdog.service" "$SRC/systemd/shieldhero-watchdog.timer" /etc/systemd/system/
cp "$SRC/systemd/shieldhero.desktop" /usr/share/applications/shieldhero.desktop
ln -sf "$DEST/shieldhero/shieldhero.py" /usr/local/bin/shieldhero

systemctl daemon-reload
systemctl enable --now shieldhero.service shieldhero-watchdog.timer
for i in 1 2 3 4 5 6 7 8 9 10; do [ -s /var/lib/shieldhero/ui-token ] && break; sleep 0.5; done
echo "ShieldHero Linux is installed and protecting this computer."
echo "Open it from your app menu (ShieldHero) or run: shieldhero open"

#!/bin/sh
# Removes ShieldHero Linux. Only works after protection was turned off in the app (typed challenge).
[ "$(id -u)" = 0 ] || { echo "Run as root: sudo /opt/shieldhero/uninstall.sh"; exit 1; }
python3 /opt/shieldhero/shieldhero/shieldhero.py cleanup
[ $? -eq 2 ] && exit 2
systemctl disable --now shieldhero-watchdog.timer 2>/dev/null
systemctl stop shieldhero.service 2>/dev/null
systemctl disable shieldhero.service 2>/dev/null
chattr -R -i /opt/shieldhero 2>/dev/null
for f in shieldhero.service shieldhero-watchdog.service shieldhero-watchdog.timer; do
    chattr -i /etc/systemd/system/$f 2>/dev/null; rm -f /etc/systemd/system/$f
    chattr -R -i /etc/systemd/system/$f.d 2>/dev/null; rm -rf /etc/systemd/system/$f.d
done
chattr -i /var/lib/shieldhero/settings.json 2>/dev/null
for f in /etc/apt/apt.conf.d/05shieldhero /etc/pacman.d/hooks/00-shieldhero.hook; do
    chattr -i "$f" 2>/dev/null; rm -f "$f"
done
rm -rf /run/systemd/system/shieldhero.service.d
systemctl daemon-reload
rm -f /usr/local/bin/shieldhero /usr/share/applications/shieldhero.desktop
rm -rf /opt/shieldhero /var/lib/shieldhero
echo "ShieldHero Linux has been removed."

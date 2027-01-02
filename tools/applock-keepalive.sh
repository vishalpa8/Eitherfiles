#!/system/bin/sh
# Runs on the phone (started by keep-applock-alive.ps1). Every 20 s, if Aether Files has no process, pings it
# so App Lock starts again, even after a force-stop. Ends when the phone restarts.
PKG=app.aetherfiles
LOCK=/data/local/tmp/applock-keepalive.pid
if [ -f "$LOCK" ] && kill -0 "$(cat $LOCK)" 2>/dev/null; then exit 0; fi
echo $$ > "$LOCK"
while true; do
  if [ -z "$(pidof $PKG)" ]; then
    am broadcast -f 32 -a app.aetherfiles.feature.applock.PING -n $PKG/.feature.applock.AppLockPingReceiver >/dev/null 2>&1
  fi
  sleep 20
done
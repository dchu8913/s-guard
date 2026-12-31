#!/system/bin/sh
VERSION=0.7.0
PIDFILE=/data/local/tmp/sguard_watchdog.pid
LOCK=/data/local/tmp/sguard_watchdog.lock
STATE=/data/local/tmp/sguard_state
LOG=/data/local/tmp/sguard_watchdog.log
umask 077
mkdir -p "$STATE"
if ! mkdir "$LOCK" 2>/dev/null; then
    other=$(cat "$LOCK/pid" 2>/dev/null)
    if [ -n "$other" ] && [ -r "/proc/$other/cmdline" ] && tr '\000' ' ' < "/proc/$other/cmdline" | grep -qF /data/local/tmp/sguard_watchdog.sh; then exit 0; fi
    rm -f "$LOCK/pid"
    rmdir "$LOCK" 2>/dev/null
    mkdir "$LOCK" 2>/dev/null || exit 1
fi
echo $$ > "$LOCK/pid"
echo $$ > "$PIDFILE"
cleanup() {
    if [ "$(cat "$PIDFILE" 2>/dev/null)" = "$$" ]; then rm -f "$PIDFILE"; fi
    if [ "$(cat "$LOCK/pid" 2>/dev/null)" = "$$" ]; then rm -f "$LOCK/pid"; rmdir "$LOCK" 2>/dev/null; fi
}
trap cleanup EXIT
trap 'exit 0' TERM INT
log() {
    if [ "$(wc -c < "$LOG" 2>/dev/null)" -gt 131072 ] 2>/dev/null; then
        tail -n 200 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
    fi
    echo "$(date '+%F %T') $*" >> "$LOG"
}
read_services() {
    current=$(settings --user 0 get secure enabled_accessibility_services)
    [ "$current" = null ] && current=
}
without_target() {
    rest=
    oldIFS=$IFS; IFS=:
    for item in $current; do
        canonical=$item
        case "$item" in "$pkg/".*) canonical="$pkg/$pkg.${item#*/.}";; esac
        if [ -n "$item" ] && [ "$canonical" != "$component" ]; then rest="${rest:+$rest:}$item"; fi
    done
    IFS=$oldIFS
}
add_target() {
    # Re-read before merging, so other enabled accessibility services are preserved.
    read_services
    without_target
    settings --user 0 put secure enabled_accessibility_services "${rest:+$rest:}$component"
    settings --user 0 put secure accessibility_enabled 1
}
restore() {
    # The shell can clear a cleaner's force-stop state without opening the target UI.
    CLASSPATH=/data/local/tmp/sguard-bridge.jar app_process /system/bin local.sguard.bridge.PackageBridge "$pkg" >> "$LOG" 2>&1 || return 1
    read_services
    without_target
    if [ "$rest" != "$current" ]; then
        settings --user 0 put secure enabled_accessibility_services "$rest"
        sleep 0.3
    fi
    add_target
}
log "watchdog v$VERSION started pid=$$"
tick=0
lastConfig=
while true; do
    cfg=$(settings --user 0 get secure sguard_config_v1)
    control=${cfg%%;*}
    protected=${control%%\|*}
    remain=${control#*\|}
    shizuku=${remain%%\|*}
    unlocked=${remain#*\|}
    case "$protected:$shizuku:$unlocked" in [01]:[01]:[01]) ;; *) sleep 5; continue;; esac
    if [ "$protected" = 0 ] && [ "$shizuku" = 0 ]; then log 'all protection paused by user'; exit 0; fi
    if [ "$shizuku" = 1 ] && ! pidof shizuku_server >/dev/null 2>&1; then
        now=$(date +%s)
        retry=$(cat "$STATE/shizuku.retry" 2>/dev/null); [ -n "$retry" ] || retry=0
        if [ "$now" -ge "$retry" ] 2>/dev/null; then
            echo $((now + 60)) > "$STATE/shizuku.retry"
            log 'Shizuku missing; restoring (60s backoff)'
            apk=$(pm path moe.shizuku.privileged.api | head -n1 | cut -d: -f2-)
            if [ -n "$apk" ]; then
                dir=$(dirname "$apk")
                lib=$(find "$dir/lib" -name libshizuku.so -type f 2>/dev/null | head -n1)
                [ -x "$lib" ] && "$lib" --apk="$apk" >> /data/local/tmp/sguard_starter.log 2>&1
                sleep 2
                if pidof shizuku_server >/dev/null 2>&1; then log "Shizuku restored pid=$(pidof shizuku_server)"; else log 'Shizuku restore attempt produced no server process'; fi
            else
                log 'Shizuku package not found; cannot restore'
            fi
        fi
    fi
    if [ $((tick % 2)) = 0 ]; then
        if ! pidof sguard-keepalive >/dev/null 2>&1; then
            CLASSPATH=/data/local/tmp/sguard-bridge.jar nohup app_process /system/bin --nice-name=sguard-keepalive local.sguard.bridge.KeepAliveBridge </dev/null >/dev/null 2>&1 &
        fi
        if ! pidof sguard-notifications >/dev/null 2>&1; then
            CLASSPATH=/data/local/tmp/sguard-bridge.jar nohup app_process /system/bin --nice-name=sguard-notifications local.sguard.bridge.NotificationBridge daemon </dev/null >/dev/null 2>&1 &
        fi
        if ! pidof local.sguard.recovery >/dev/null 2>&1; then
            log 'S-Guard service missing; restarting without UI'
            am start-foreground-service --user 0 -n local.sguard.recovery/.RecoveryService >> "$LOG" 2>&1
        fi
    fi
    if [ $((tick % 6)) = 0 ]; then
        echo "$(date +%s)|$VERSION|$$" > "$STATE/heartbeat"
    fi
    targets=${cfg#*;}
    if [ "$cfg" != "$lastConfig" ] || [ $((tick % 12)) = 0 ]; then
        for base in local.sguard.recovery; do
            cmd deviceidle whitelist +"$base" >/dev/null 2>&1
            cmd appops set --user 0 "$base" RUN_IN_BACKGROUND allow >/dev/null 2>&1
            cmd appops set --user 0 "$base" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1
            cmd appops set --user 0 "$base" AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore >/dev/null 2>&1
            am set-inactive --user 0 "$base" false >/dev/null 2>&1
            am set-standby-bucket --user 0 "$base" active >/dev/null 2>&1
        done
        if [ "$protected" = 1 ] && [ "$unlocked" = 1 ]; then
            # shortcut: Keep existing background exemptions when protection is removed; users can revoke them in system settings.
            printf '%s\n' "$targets" | tr ';' '\n' | while IFS='|' read -r base component a k; do
                [ -n "$base" ] || continue
                case "$base" in *[!A-Za-z0-9_.]*) continue;; esac
                cmd deviceidle whitelist +"$base" >/dev/null 2>&1
                cmd appops set --user 0 "$base" RUN_IN_BACKGROUND allow >/dev/null 2>&1
                cmd appops set --user 0 "$base" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1
                cmd appops set --user 0 "$base" AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore >/dev/null 2>&1
                am set-inactive --user 0 "$base" false >/dev/null 2>&1
                am set-standby-bucket --user 0 "$base" active >/dev/null 2>&1
            done
        fi
    fi
    if [ "$protected" = 1 ] && [ "$unlocked" = 1 ]; then
        printf '%s\n' "$targets" | tr ';' '\n' | while IFS='|' read -r pkg component accessibility keepalive; do
            [ -n "$pkg" ] && [ -n "$component" ] || continue
            case "$pkg" in *[!A-Za-z0-9_.]*) continue;; esac
            case "$component" in *[!A-Za-z0-9_./\$]*) continue;; esac
            [ "$accessibility" = 1 ] || continue
            now=$(date +%s)
            read_services
            without_target
            pids=$(pidof "$pkg")
            reason=
            [ "$rest" = "$current" ] && reason=authorization_missing
            [ -z "$pids" ] && [ "$keepalive" = 1 ] && reason=process_missing
            if [ -z "$reason" ] && [ $((tick % 6)) = 0 ]; then
                if ! dumpsys activity services "$component" 2>/dev/null | grep -q 'requested=true received=true hasBound=true'; then reason=service_not_bound; fi
            fi
            [ -n "$reason" ] || continue
            retry=$(cat "$STATE/$pkg.retry" 2>/dev/null)
            [ -n "$retry" ] || retry=0
            [ "$now" -ge "$retry" ] 2>/dev/null || continue
            # Respect packages deliberately disabled or uninstalled by the user.
            if ! pm list packages --user 0 -e "$pkg" | grep -qxF "package:$pkg"; then
                echo $((now + 120)) > "$STATE/$pkg.retry"
                continue
            fi
            echo $((now + 15)) > "$STATE/$pkg.retry"
            log "restore $pkg reason=$reason previous_pid=${pids:-none}"
            restore
        done
    fi
    if [ "$cfg" != "$lastConfig" ]; then log 'protection configuration updated'; lastConfig=$cfg; fi
    tick=$((tick + 1))
    sleep 5
done

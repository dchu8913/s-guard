#!/system/bin/sh
# Only ask Android to reclaim safe background processes. No force-stop or data removal.
cfg=$(settings --user 0 get secure sguard_config_v1)
targets=${cfg#*;}
protected=':local.sguard.recovery:moe.shizuku.privileged.api:'
for entry in $(printf '%s' "$targets" | tr ';' ' '); do
    pkg=${entry%%\|*}
    case "$pkg" in ''|*[!A-Za-z0-9_.]*) continue;; esac
    protected="$protected$pkg:"
done
requested=0
skipped=0
for pkg in $(pm list packages --user 0 -3 | cut -d: -f2); do
    case "$protected" in *":$pkg:"*) skipped=$((skipped + 1)); continue;; esac
    pidof "$pkg" >/dev/null 2>&1 || continue
    if [ "$1" != --dry-run ]; then am kill --user 0 "$pkg" >/dev/null 2>&1; fi
    requested=$((requested + 1))
done
echo "CLEAN_REQUESTED:$requested"
echo "SKIPPED_PROTECTED:$skipped"

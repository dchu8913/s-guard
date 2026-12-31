param([string]$AdbPath='adb',[Parameter(Mandatory=$true)][string]$Serial)
$ErrorActionPreference='Stop'
$deviceArgs=@('-s',$Serial)
$assetDir=Join-Path $PSScriptRoot 'app\src\main\assets'
$files=@('sguard_watchdog.sh','sguard-bridge.jar','sguard_clean.sh')
$digest=[Security.Cryptography.SHA256]::Create()
$bytes=[IO.MemoryStream]::new()
$random=[byte[]]::new(32); $generator=[Security.Cryptography.RandomNumberGenerator]::Create()
try {$generator.GetBytes($random)} finally {$generator.Dispose()}
$token=([BitConverter]::ToString($random)).Replace('-','').ToLowerInvariant()
try {
    foreach($name in $files){$data=[IO.File]::ReadAllBytes((Join-Path $assetDir $name));$bytes.Write($data,0,$data.Length)}
    $auth=[Text.Encoding]::ASCII.GetBytes($token); $bytes.Write($auth,0,$auth.Length)
    $hash=([BitConverter]::ToString($digest.ComputeHash($bytes.ToArray()))).Replace('-','').ToLowerInvariant()
} finally {$bytes.Dispose();$digest.Dispose()}
foreach($name in $files){
    & $AdbPath @deviceArgs push (Join-Path $assetDir $name) ('/data/local/tmp/'+$name+'.usb')
    if($LASTEXITCODE){throw "Failed to push $name"}
}
$token | & $AdbPath @deviceArgs shell 'umask 077; cat > /data/local/tmp/sguard_bridge.auth.usb'
if($LASTEXITCODE){throw 'Failed to install bridge authentication'}
foreach($permission in @('android.permission.WRITE_SECURE_SETTINGS','android.permission.DUMP')){
    & $AdbPath @deviceArgs shell pm grant local.sguard.recovery $permission
    if($LASTEXITCODE){throw "Failed to grant $permission"}
}
$command=@'
p=$(cat /data/local/tmp/sguard_watchdog.pid 2>/dev/null)
case "$p" in ''|*[!0-9]*) ;; *) if [ -r /proc/$p/cmdline ] && tr '\000' ' ' < /proc/$p/cmdline | grep -qF /data/local/tmp/sguard_watchdog.sh; then kill "$p"; for n in $(seq 1 20); do kill -0 "$p" 2>/dev/null || break; sleep 0.2; done; if [ -r /proc/$p/cmdline ] && tr '\000' ' ' < /proc/$p/cmdline | grep -qF /data/local/tmp/sguard_watchdog.sh; then kill -9 "$p"; fi; fi;; esac
for name in sguard-keepalive sguard-notifications; do p=$(pidof "$name"); [ -z "$p" ] || kill $p; done
for name in sguard_watchdog.sh sguard-bridge.jar sguard_clean.sh; do chmod 700 /data/local/tmp/$name.usb && mv /data/local/tmp/$name.usb /data/local/tmp/$name || exit 1; done
chmod 600 /data/local/tmp/sguard_bridge.auth.usb && mv /data/local/tmp/sguard_bridge.auth.usb /data/local/tmp/sguard_bridge.auth || exit 1
echo '{HASH}' > /data/local/tmp/sguard_watchdog.hash
nohup setsid sh /data/local/tmp/sguard_watchdog.sh </dev/null >/dev/null 2>&1 &
sleep 1
am start-foreground-service --user 0 -n local.sguard.recovery/.RecoveryService --es local_bridge_token '{TOKEN}'
test -s /data/local/tmp/sguard_watchdog.pid || exit 1
echo SGUARD_ADB_ACTIVATED
'@
& $AdbPath @deviceArgs shell ($command.Replace('{HASH}',$hash).Replace('{TOKEN}',$token).Replace("`r`n","`n"))
if($LASTEXITCODE){throw 'ADB activation failed'}

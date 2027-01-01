#!/usr/bin/env bash
# Trusted build-host preflight. No plugin code is executed here.
set -euo pipefail

[[ "$(uname -s)" == Linux ]] || { echo 'Linux sandbox preflight requires Linux.' >&2; exit 2; }
manager_group="$(/usr/bin/systemctl --user show --property=ControlGroup --value)"
[[ "$manager_group" =~ ^/user.slice/user-[0-9]+.slice/user@[0-9]+.service$ ]] || {
  echo 'A systemd user manager with cgroup v2 is required.' >&2
  exit 2
}
unit="mardexas-preflight-$(cat /proc/sys/kernel/random/uuid).service"
limits="/sys/fs/cgroup${manager_group}/mardexasplugins.slice/$unit"
cleanup() { /usr/bin/timeout 10 /usr/bin/systemctl --user stop "$unit" >/dev/null 2>&1 || true; }
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Match the runtime's namespace restrictions and resource limits. Only this fixed,
# trusted shell check receives the system tools below; no plugin is loaded.
/usr/bin/timeout 30 /usr/bin/systemd-run --user --pipe --wait --collect --quiet \
  --unit="$unit" --slice=mardexasplugins.slice \
  --property=MemoryMax=512M --property=MemorySwapMax=0 --property=CPUQuota=20% \
  --property=CPUQuotaPeriodSec=5ms --property=CPUWeight=1 --property=Nice=19 --property=LimitNICE=0 \
  --property=CPUSchedulingPolicy=idle \
  --property=TasksMax=64 --property=KillMode=control-group --property=TimeoutStopSec=2s \
  --property=RuntimeMaxSec=25 --property=LimitCORE=0 --property=UMask=0077 \
  /usr/bin/bwrap --unshare-all --unshare-user --unshare-cgroup \
  --disable-userns --assert-userns-disabled --die-with-parent --new-session \
  --cap-drop ALL --clearenv --setenv LANG C.UTF-8 --setenv HOME /tmp \
  --ro-bind /usr /usr --symlink usr/bin /bin --symlink usr/lib /lib \
  --symlink usr/lib64 /lib64 --dir /etc --ro-bind /etc/ld.so.cache /etc/ld.so.cache \
  --proc /proc --dev /dev --size 8388608 --tmpfs /tmp \
  --ro-bind "$limits" /limits --chdir /tmp --remount-ro / \
  /bin/sh -eu -c '
    test "$(cat /limits/memory.max)" = 536870912
    test "$(cat /limits/memory.swap.max)" = 0
    test "$(cat /limits/pids.max)" = 64
    read quota period < /limits/cpu.max
    test "$quota" != max
    test "$quota" -gt 0
    test "$quota" -le "$((period / 5))"
    test "$period" -le 5000
    test "$(cat /limits/cpu.weight)" = 1
    grep -Eq "^policy[[:space:]]*:[[:space:]]*5$" /proc/self/sched
    test -z "${DBUS_SESSION_BUS_ADDRESS-}"
    echo LINUX_SANDBOX_PREFLIGHT_OK
  '

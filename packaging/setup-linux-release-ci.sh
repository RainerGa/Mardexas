#!/usr/bin/env bash
# Provision only an ephemeral GitHub Actions runner, never a developer machine.
set -euo pipefail
if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_OS:-}" != Linux || -z "${GITHUB_ENV:-}" ]]; then
  echo 'This setup script is only for Linux GitHub Actions release jobs.' >&2
  exit 2
fi
sudo apt-get update
sudo apt-get install --yes build-essential libz-dev libgtk-3-0t64 xvfb xauth \
  libfreetype6 fontconfig bubblewrap dbus-user-session apparmor-profiles

# Ubuntu mediates unprivileged user namespaces with AppArmor. Load the
# distribution's Bubblewrap-specific profile and retain the runtime preflight.
profile=/etc/apparmor.d/bwrap-userns-restrict
if [[ ! -f "$profile" ]]; then
  profile=/usr/share/apparmor/extra-profiles/bwrap-userns-restrict
fi
sudo apparmor_parser -r "$profile"

runner_uid="$(id -u)"
sudo systemctl start "user@${runner_uid}.service"
export XDG_RUNTIME_DIR="/run/user/$runner_uid"
export DBUS_SESSION_BUS_ADDRESS="unix:path=$XDG_RUNTIME_DIR/bus"
[[ -S "$XDG_RUNTIME_DIR/bus" ]] || { echo 'User session bus unavailable.' >&2; exit 2; }
bash "$(dirname "$0")/check-linux-sandbox.sh"
{
  echo "XDG_RUNTIME_DIR=$XDG_RUNTIME_DIR"
  echo "DBUS_SESSION_BUS_ADDRESS=$DBUS_SESSION_BUS_ADDRESS"
} >> "$GITHUB_ENV"

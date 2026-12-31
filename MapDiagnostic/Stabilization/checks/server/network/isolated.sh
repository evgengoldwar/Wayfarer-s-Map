#!/usr/bin/env bash
# Run only in this throw-away lab. No existing game profile or external network is mounted.
set -euo pipefail
cd "$(dirname "$0")"
here=$PWD
[[ ${DISPLAY:-} =~ ^:[0-9]+(\.[0-9]+)?$ ]] || { echo "A local X display is required"; exit 1; }
args=(
 --unshare-net --unshare-pid --die-with-parent --new-session --clearenv
 --ro-bind /usr /usr --ro-bind /etc /etc --ro-bind /sys /sys
 --symlink usr/lib /lib --symlink usr/lib /lib64 --symlink usr/bin /bin --symlink usr/bin /sbin
 --proc /proc --dev /dev --dev-bind-try /dev/dri /dev/dri --tmpfs /tmp
 --ro-bind /tmp/.X11-unix /tmp/.X11-unix --tmpfs "$HOME"
 --dir "$HOME/.local/share/applications" --dir "$HOME/.local/share/icons" --dir "$HOME/.cache" --dir "$HOME/.config"
 --perms 0700 --dir /tmp/runtime --setenv XDG_RUNTIME_DIR /tmp/runtime --setenv XDG_DATA_HOME "$HOME/.local/share"
 --setenv DISPLAY "$DISPLAY" --setenv HOME "$HOME" --setenv PATH /usr/bin
 --setenv LANG C.UTF-8 --setenv LC_ALL C.UTF-8 --setenv USER "$(id -un)"
 --setenv LIBGL_ALWAYS_SOFTWARE 1 --setenv LP_NUM_THREADS 3 --setenv ALSOFT_DRIVERS null
 --setenv JAVA_HOME "$HOME/.jdks/ms-25.0.4"
)
if [[ -f "${XAUTHORITY:-$HOME/.Xauthority}" ]]; then
    args+=(--ro-bind "${XAUTHORITY:-$HOME/.Xauthority}" /tmp/.Xauthority --setenv XAUTHORITY /tmp/.Xauthority)
fi
case "${1:-}" in
 preflight)
  exec bwrap "${args[@]}" --ro-bind "$here/preflight.py" /tmp/preflight.py --chdir /tmp -- /usr/bin/python3 -B preflight.py
  ;;
 run|dry)
  # Reuse cached build dependencies only. The Gradle user home and daemon registry are private to the sandbox.
  args+=(--ro-bind "$HOME/.jdks" "$HOME/.jdks"
         --overlay-src /tmp/blowdryer-cache --tmp-overlay /tmp/blowdryer-cache
         --overlay-src "$HOME/.gradle/caches" --tmp-overlay "$HOME/.gradle/caches"
         --overlay-src "$HOME/.gradle/wrapper" --tmp-overlay "$HOME/.gradle/wrapper"
         --overlay-src "$HOME/.gradle/jdks" --tmp-overlay "$HOME/.gradle/jdks"
         --ro-bind "$here/../project" "$(realpath "$here/../project")"
         --ro-bind "$here/../test-server.py" "$(realpath "$here/../test-server.py")"
         --bind "$here" "$here" --chdir "$here")
  if [[ $1 == dry ]]; then
    exec bwrap "${args[@]}" -- /usr/bin/python3 -u -B preflight.py files
  fi
  exec bwrap "${args[@]}" -- /usr/bin/python3 -u -B driver.py
  ;;
 *) echo "Use preflight or run"; exit 2;;
esac

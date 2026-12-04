#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Holds a test gateway's container to a test bed profile's CPU and memory, and takes the limits
# off again.
#
# Usage: scripts/gateway-limits.sh apply|undo|show <container-name> [--profile P]   (Windows: Git
#        Bash, or scripts\gateway-limits.ps1)
#
#   apply    docker update: the profile's CPUs as a CPU-time quota (the same as --cpus, but one
#            Docker can take off again) and its memory, with no swap. --profile average (default),
#            low or full (no limits). Restart the gateway afterwards (docker restart) so its JVM
#            sizes its thread pools to the limits; setup-ignition-container --profile does all this
#   undo     no limits again (as setup-ignition-container made the container). Docker can't take a
#            memory limit off, so it becomes all of Docker's memory, which is the same thing
#   show     the container's limits and heap
#
# A quota caps CPU time, not a core's speed: one busy thread still runs at this machine's full speed
# until the quota runs out, then waits. The heap is fixed when the container is created
# (setup-ignition-container --heap, or --profile, which takes the profile's). Only for your own test
# gateways. Needs Python 3 (python) to read the profiles.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 2 ] || { sed -n '5,22p' "$0"; exit 1; }
ACTION="$1"; NAME="$2"; shift 2
PROFILE=average
while [ $# -gt 0 ]; do
    case "$1" in
        --profile) PROFILE="$2"; shift ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
require_docker
require_container "$NAME"

hc() { docker inspect "$NAME" --format "{{.HostConfig.$1}}"; }
# setup-ignition-container passes "wrapper.java.maxmemory=MB" after "--" in the container's command
heap() {
    local h
    h=$(docker inspect "$NAME" --format '{{range .Args}}{{println .}}{{end}}' | sed -n 's/^wrapper\.java\.maxmemory=\([0-9]*\)\r\{0,1\}$/\1/p' | head -1)
    echo "${h:-1024}"   # the image's own default
}
show() {
    local nano quota period mem total cpus memtxt
    nano=$(hc NanoCpus); quota=$(hc CpuQuota); period=$(hc CpuPeriod); mem=$(hc Memory)
    total=$(docker info --format '{{.MemTotal}}')
    if [ "$nano" -gt 0 ]; then cpus=$(awk "BEGIN{printf \"%g\", $nano/1e9}")
    elif [ "$quota" -gt 0 ]; then cpus=$(awk "BEGIN{printf \"%g (a quota of %d us per %d us)\", $quota/$period, $quota, $period}")
    else cpus="no limit"; fi
    if [ "$mem" -gt 0 ] && [ "$mem" -lt "$total" ]; then memtxt=$(awk "BEGIN{printf \"%.1f GB\", $mem/1073741824}")
    else memtxt="no limit"; fi
    echo "$NAME: CPUs $cpus, memory $memtxt, heap $(heap) MB"
}
bytes() {
    case "$1" in
        *g) echo $(( ${1%g} * 1073741824 )) ;;
        *m) echo $(( ${1%m} * 1048576 )) ;;
        *k) echo $(( ${1%k} * 1024 )) ;;
        *)  echo "$1" ;;
    esac
}

case "$ACTION" in
    show) show ;;
    apply)
        label=$(profile_field "$PROFILE" label) || exit 1
        cpus=$(profile_field "$PROFILE" gateway.cpus)
        memory=$(profile_field "$PROFILE" gateway.memory)
        u=()
        if awk "BEGIN{exit !($cpus > 0)}"; then
            # Someone set --cpus before: Docker then refuses a period and quota, so stay with it
            if [ "$(hc NanoCpus)" -gt 0 ]; then u+=(--cpus "$cpus")
            else u+=(--cpu-period 100000 --cpu-quota "$(awk "BEGIN{printf \"%d\", $cpus * 100000}")"); fi
        fi
        if [ "$memory" != 0 ]; then
            u+=(--memory "$memory" --memory-swap "$memory")
            h=$(heap)
            if [ "$h" -ge $(( $(bytes "$memory") / 1048576 - 1024 )) ]; then
                echo "WARNING: the gateway's heap ($h MB) leaves under 1 GB of $memory for everything else: it may be killed for memory. The profile's heap is $(profile_field "$PROFILE" gateway.heapMB) MB (setup-ignition-container --profile $PROFILE)." >&2
            fi
        fi
        if [ ${#u[@]} -eq 0 ]; then echo "Profile $label sets no gateway limits."; exit 0; fi
        docker update "${u[@]}" "$NAME" >/dev/null || die "docker update ${u[*]} $NAME failed"
        echo "Applied $label: docker update ${u[*]} $NAME"
        show ;;
    undo)
        total=$(docker info --format '{{.MemTotal}}')
        u=(--cpu-period 100000 --cpu-quota -1)
        if [ "$(hc NanoCpus)" -gt 0 ]; then
            # Docker can't take --cpus off a container (0 is ignored): recreate it for none
            echo "WARNING: $NAME was given --cpus, which Docker can't take off: its CPUs stay as they are." >&2
            u=()
        fi
        # A swap limit first, then none: Docker refuses "no swap limit" while a smaller one stands
        docker update "${u[@]}" --memory "$total" --memory-swap $((2 * total)) "$NAME" >/dev/null || die "docker update failed"
        docker update --memory "$total" --memory-swap -1 "$NAME" >/dev/null || die "docker update (swap) failed"
        echo "Limits off (restart the gateway for its JVM to see all the CPUs again)."
        show ;;
    *) die "unknown action $ACTION (apply, undo or show)" ;;
esac

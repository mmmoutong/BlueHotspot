#!/system/bin/sh
# Runs in the existing Root helper. Only arguments constructed by the Android server reach this file.
set -eu
PATH=/system/bin

mode=$1
downstream=$2
upstream=$3
dns=$4
table=$5
subnet=$6
priority=20847

valid_interface() {
    case "$1" in
        ""|[!a-zA-Z0-9]*|*[!a-zA-Z0-9_.-]*) return 1 ;;
    esac
    [ "${#1}" -le 15 ]
}

check_offload() {
    if [ "$(settings get global tether_offload_disabled)" != 1 ]; then
        echo "The Android tethering hardware acceleration setting is enabled."
        exit 20
    fi
    dump=$(dumpsys -t 4 tethering)
    if ! printf '%s\n' "$dump" | grep -Eq '^[[:space:]]*Offload HALs not started[[:space:]]*$'; then
        echo "Unable to confirm that the tethering hardware offload is stopped."
        exit 20
    fi
    if ! printf '%s\n' "$dump" | grep -Eq '^[[:space:]]*mIsBpfEnabled: false[[:space:]]*$'; then
        echo "Unable to confirm that tethering eBPF offload is disabled."
        exit 20
    fi
}

replace_chain() {
    ctl=$1 restore=$2 family_table=$3 hook=$4 chain=$5
    shift 5
    if ! "$ctl" -w 2 -t "$family_table" -S "$chain" >/dev/null 2>&1; then
        "$ctl" -w 2 -t "$family_table" -N "$chain"
    fi
    attach=''
    if ! "$ctl" -w 2 -t "$family_table" -C "$hook" -j "$chain" >/dev/null 2>&1; then
        attach="-I $hook 1 -j $chain"
    fi
    {
        printf '*%s\n-F %s\n' "$family_table" "$chain"
        if [ "$#" -gt 0 ]; then printf '%s\n' "$@"; fi
        if [ -n "$attach" ]; then printf '%s\n' "$attach"; fi
        printf 'COMMIT\n'
    } | "$restore" -w 2 --noflush
}

remove_chain() {
    ctl=$1 family_table=$2 hook=$3 chain=$4
    rules=$("$ctl" -w 2 -t "$family_table" -S)
    if printf '%s\n' "$rules" | grep -Fxq -- "-A $hook -j $chain"; then
        "$ctl" -w 2 -t "$family_table" -D "$hook" -j "$chain"
    fi
    if printf '%s\n' "$rules" | grep -Fxq -- "-N $chain"; then
        "$ctl" -w 2 -t "$family_table" -F "$chain"
        "$ctl" -w 2 -t "$family_table" -X "$chain"
    fi
}

remove_route() {
    [ "$table" -ne 0 ] || return 0
    owned=$(ip -4 rule show pref "$priority" iif "$downstream" table "$table")
    if [ -n "$owned" ]; then
        ip -4 rule del pref "$priority" iif "$downstream" lookup "$table"
    fi
}

block_forwarding() {
    replace_chain iptables iptables-restore filter FORWARD BLUEHOTSPOT_V4 \
        "-A BLUEHOTSPOT_V4 -i $downstream -j DROP" \
        "-A BLUEHOTSPOT_V4 -o $downstream -j DROP"
    replace_chain ip6tables ip6tables-restore filter FORWARD BLUEHOTSPOT_V6 \
        "-A BLUEHOTSPOT_V6 -i $downstream -j DROP" \
        "-A BLUEHOTSPOT_V6 -o $downstream -j DROP"
    # The platform can answer queries addressed to the hotspot gateway using its own upstream.
    # Only redirected IPv4 DNS should leave the client while sharing.
    replace_chain iptables iptables-restore filter INPUT BLUEHOTSPOT_DNS \
        "-A BLUEHOTSPOT_DNS -i $downstream -p udp --dport 53 -j DROP" \
        "-A BLUEHOTSPOT_DNS -i $downstream -p tcp --dport 53 -j DROP"
    replace_chain ip6tables ip6tables-restore filter INPUT BLUEHOTSPOT_DNS \
        "-A BLUEHOTSPOT_DNS -i $downstream -p udp --dport 53 -j DROP" \
        "-A BLUEHOTSPOT_DNS -i $downstream -p tcp --dport 53 -j DROP"
}

remove_redirect() {
    remove_route
    remove_chain iptables nat PREROUTING BLUEHOTSPOT_DNS
    remove_chain iptables nat POSTROUTING BLUEHOTSPOT_NAT
}

if [ "$mode" = check ]; then
    check_offload
    [ -z "$(ip -4 rule show pref "$priority")" ] || exit 22
    exit 0
fi

valid_interface "$downstream" || exit 2
case "$table" in ""|*[!0-9]*) exit 2 ;; esac

case "$mode" in
    apply)
        check_offload
        valid_interface "$upstream" && [ "$downstream" != "$upstream" ] || exit 2
        case "$dns" in ""|*[!0-9.]*) exit 2 ;; esac
        case "$subnet" in ""|*[!0-9./]*) exit 2 ;; esac
        [ "$table" -gt 1000 ] || exit 2
        ip -4 route show table "$table" default dev "$upstream" | grep -Eq '^default( |$)' || exit 21
        [ -z "$(ip -4 rule show pref "$priority")" ] || exit 22
        block_forwarding
        ip -4 rule add pref "$priority" iif "$downstream" lookup "$table"
        replace_chain iptables iptables-restore nat POSTROUTING BLUEHOTSPOT_NAT \
            "-A BLUEHOTSPOT_NAT -s $subnet -o $upstream -j MASQUERADE"
        replace_chain iptables iptables-restore nat PREROUTING BLUEHOTSPOT_DNS \
            "-A BLUEHOTSPOT_DNS -i $downstream -p udp --dport 53 -j DNAT --to-destination $dns" \
            "-A BLUEHOTSPOT_DNS -i $downstream -p tcp --dport 53 -j DNAT --to-destination $dns"
        replace_chain iptables iptables-restore filter FORWARD BLUEHOTSPOT_V4 \
            "-A BLUEHOTSPOT_V4 -i $downstream -o $upstream -j ACCEPT" \
            "-A BLUEHOTSPOT_V4 -i $upstream -o $downstream -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT" \
            "-A BLUEHOTSPOT_V4 -i $downstream -j DROP" \
            "-A BLUEHOTSPOT_V4 -o $downstream -j DROP"
        ;;
    block)
        block_forwarding
        remove_redirect
        ;;
    clear)
        remove_redirect
        remove_chain iptables filter INPUT BLUEHOTSPOT_DNS
        remove_chain ip6tables filter INPUT BLUEHOTSPOT_DNS
        remove_chain ip6tables filter FORWARD BLUEHOTSPOT_V6
        remove_chain iptables filter FORWARD BLUEHOTSPOT_V4
        ;;
    *) exit 2 ;;
esac

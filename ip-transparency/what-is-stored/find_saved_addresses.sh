#!/bin/bash
# Searches everything the server has saved for IPv4 addresses. Run it on the live
# server as root. Usage: bash find_saved_addresses.sh [server folder]
#
# Left out are vpn-lists and places, the public lists that were downloaded, and
# worlds and servers, the maps. Look into them if you like.
cd "${1:-/opt/ogffa}" || exit 1
address='\b([0-9]{1,3}\.){3}[0-9]{1,3}\b'
own='^(127\.|0\.0\.0\.0)' # the computer itself

echo '== Text files'
grep -rIlE "$address" --exclude-dir={vpn-lists,places,worlds,servers} --exclude='*.jar' . 2>/dev/null | while read -r file; do
    found=$(grep -oE "$address" "$file" | grep -vE "$own" | sort -u | head -5 | tr '\n' ' ')
    [ -n "$found" ] && echo "$file: $found"
done
echo '== Databases'
find . -name '*.sqlite' | while read -r file; do
    found=$(sqlite3 "file:$file?mode=ro" .dump | grep -aoE "$address" | grep -vE "$own" | sort -u | head -5 | tr '\n' ' ')
    echo "$file: ${found:-none}"
done
echo '== Log of the server'
journalctl -u ogffa.service -o cat | grep -oE "$address" | grep -vE "$own" | sort -u | head
echo 'Done. 10.0.0.0 in proxy/config.yml is an example in the manual of the proxy, and'
echo '17.0.21.1 in proxy/DEPENDENCIES.md is a version of Java.'

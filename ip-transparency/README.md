# How og ffa handles IP addresses

**The promise:** the server never saves the IP address of a player, and no moderator or
admin can look one up with any command. An IP never leads to a ban, and it is never used
to find other accounts of a player.

This folder has the code of the server that sees an IP address, so that you can check
that. The rest of the server is private.

## What an IP is used for

Every server on the internet sees the address of whoever connects; without it, no answer
could be sent back. While you are connected, it is used in memory for:

1. **VPN check** (`vpn-check`): is the address on a public list of VPN servers? The lists
   are downloaded and compared on the server. Your address is not sent to anybody. If you
   are refused, the log gets your name and the kind of list, not the address.
2. **Fake-lag check** (`fake-lag-check`): is your ping plausible for your rough distance?
   The distance comes from a downloaded table, not from an online service. Saved are only
   ping numbers, for 30 days. If the ping looks odd, the server sends a normal ping to your
   connection. The result is a note for the staff, or at most a kick, never a ban.
3. **Log filter** (`log-filter`): the proxy that you connect to likes to write addresses
   into its log. This replaces them with `[hidden]` before anything reaches the disk.

## What is saved

`what-is-stored/database_tables.txt` lists every table of the databases. For finding other
accounts of a banned player, the server uses a scrambled code of the device ID, not the IP.

`what-is-stored/find_saved_addresses.sh` searches a running server for saved addresses.

## What this does not prove

- You cannot see from here that the live server runs exactly this code. Somebody you trust
  can check that on the server itself, with the script.
- The company that hosts the server handles the traffic, as with any website.
- Whoever has full access to a server could always watch its live connections with the tools
  of the operating system. The promise is that this is not done, and that the server offers
  no command for it.

Places marked `[LEFT OUT]` are the names of the VPN lists and the rules for recognising
fake lag. They would only help cheaters. No address goes into them that is not shown here.

The code is published for reading. All rights reserved.

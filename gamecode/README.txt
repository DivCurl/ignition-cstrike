Ignition Counter-Strike @VERSION@: the game code
================================================

This folder is Counter-Strike's game code for the Ignition Counter-Strike module, version
@VERSION@, built from the project's source: the client library and the menu (cs16-client and
mainui_cpp) that run in each player's browser, and the server library (ReGameDLL_CS, with the
game's own bots) that runs the matches on the gateway.

Why it's separate
-----------------

The module is free software under the GNU GPL. The game code is built with code under Valve's
Half Life 1 SDK License, which isn't compatible with the GPL, so the two aren't shipped together,
and the game code isn't released at all: you build it from the source yourself. The two are
combined only on your gateway.

Installing
----------

1. Install the module and copy your game data first (docs/install.md).
2. Copy this folder to the gateway's user-lib/cstrike/gamecode/ (on Linux, chown it to the
   gateway's user).
3. The start page shows "Game Data: Ready" within a minute. Until the files are in place it says
   "No game code".

Build the game code from the same version as the module. The module accepts the files it was
built with, or files built from the same source (gamecode.properties here records which), and
won't use another version's. After upgrading the module, build the new version's game code and
copy it over the old one.

Terms
-----

Personal, non-commercial use only. Valve's license lets this code be used and shared only for free
("restricted to non-commercial enhancements to products from Valve LLC"): don't sell it, charge for
installing it, or bundle it into paid work. Don't pass it on: whoever wants it builds their own.
You need your own copy of Counter-Strike: the game's data isn't included, and each gateway uses
its owner's copy.

Personal use means: your own gateway, not your employer's or a customer's; on a private network,
not open to the internet; no demos to clients. The gateway sends this code to each player's
browser, so whoever runs it is passing it on to their players: do that only among your own
players, and at your own responsibility.

This project isn't affiliated with or endorsed by Valve. "Counter-Strike" and "Half-Life" are
trademarks of Valve Corporation.

Licenses and source
-------------------

licenses/ holds the license of each part: cs16-client (GNU GPL v2 or later with an exception, its
Half-Life SDK parts under Valve's Half Life 1 SDK License, both in cs16-client.txt), the menu
(mainui_cpp, GNU GPL v3 or later, parts v2 or later, built with the SDK's interface.cpp),
ReGameDLL_CS (its LICENSE says MIT, but most of its files carry the GNU GPL v2 or later with an
exception for Valve's engine and games, and some Valve's notice) and the libraries built into them.
ReGameDLL_CS is reverse-engineered from Counter-Strike, which Valve built on the Half-Life SDK, so
much of it is the SDK's code. The source is cs16-client's tree at the commit
scripts/get-toolchain.sh pins (ReGameDLL_CS and mainui_cpp inside it), with the project's changes
in engine/patches/.

# BM skin and icon

Fabric client mod for Bisem Launcher.

1. **Icon in Tab** – a Bisem logo is drawn in front of the nickname of every player who runs this mod.
2. **Skin sync** – the skin the launcher installs (`resourcepacks/BisemSkin.zip`) is published to your sync
   server, and other mod users see it instead of the default skin.

See `preview/BM_skin_and_icon_preview.jpg` for what the Tab list looks like (a mock-up, not an in-game screenshot).

## Status — please read
* `server/` was run and tested (register, ownership check, query, skin download, rejection of spoofed/invalid input)
  — except the real Mojang `hasJoined` call, which could not be reached from the build sandbox.
* `mod/` is **source code that has not been compiled or run in Minecraft**. Fabric's Maven was not reachable
  where it was written. The code targets Minecraft 26.x names (`Identifier`, `PlayerSkin`, `PlayerTabOverlay`);
  a few lines are marked `NOTE:` (`PlayerSkin` constructor, session service access) and may need a one-line fix
  for your exact version. The icon part (font glyph + one mixin) is the low-risk part.

## Build the mod
```
cd mod
# fill gradle.properties from https://fabricmc.net/develop (loom_version, fabric_api_version)
gradle build            # jar appears in build/libs/BM-skin-and-icon-*.jar
```
Put the jar into the mods folder (or add it to Bisem ModStore next to bisem-optimisation).

## Run the server (needs Node 18+, public HTTPS URL)
```
cd server
PORT=8787 node server.js            # add BM_ALLOW_OFFLINE=1 to accept offline (non-premium) accounts
```
Put it behind HTTPS (Caddy / nginx). Then start the game once, open `config/bm_skin_and_icon.properties`
and set `server=https://your-domain`.

## How it works / privacy
* On world join the mod asks the server for a one-time challenge, performs Mojang's `joinServer` handshake
  with it, and the server confirms through Mojang's `hasJoined` that the player really owns that UUID.
  Nobody can claim someone else's UUID. Offline accounts can't be verified (opt-in on the server).
* Sent to the server: UUID, nickname, skin PNG (64x64 / 64x32, up to 64 KB). Nothing else. Set `enabled=false` to switch off.
* Every 20 s the mod sends the UUIDs from the Tab list and gets back which of them are Bisem users and their skin hash.
* A "Bisem user" = someone with the mod online in the last 15 min.

## Change the icon position
`PlayerTabOverlayMixin`: the glyph is put before the name; to put it after, append it instead of prepending.
Logo texture: `assets/bm_skin_and_icon/textures/font/bm_logo.png` (64x64, drawn 8 GUI px high).

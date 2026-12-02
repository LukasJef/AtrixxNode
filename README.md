<p align="center"><img src="branding/logo-512.png" alt="AtrixxNode logo" width="160"></p>

<h1 align="center">AtrixxNode</h1>

**Host a Minecraft Java server on your Android phone.** No ads, no time limits, no account required. Paper, Purpur, Fabric, Forge, and NeoForge are supported, with one-tap mods, plugins, and modpacks. You can reach the server through your own [playit.gg](https://playit.gg) tunnel or your own frp VPS.

> Free and open source (GPL-3.0). Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.

## Features

- **All the big server types:** Vanilla, Snapshots, Paper and Purpur (run every Bukkit/Spigot plugin), Fabric, Quilt, Forge, NeoForge and Arclight (mods + plugins together), including the new 26.x versions. You pick the version and AtrixxNode downloads and installs everything, including the correct Java (17 / 21 / 25).
- **Mods and plugins in one tap:** search Modrinth and CurseForge, filtered to your loader and Minecraft version. Required dependencies are installed automatically.
- **Modpacks:** browse Modrinth and CurseForge packs, or import a `.mrpack` or CurseForge `.zip`. The right loader and version are installed, and client-only mods (shaders, minimaps, HUDs) are moved out automatically.
- **Your own playit.gg tunnel:** link your account in the app and a public address is created automatically. No port forwarding, and the session never expires. The open-source [playit agent](https://github.com/playit-cloud/playit-agent) runs on the phone.
- **Your own frp:** point it at your VPS (`frps`) and optionally your own domain.
- **LAN and port forwarding:** shows your LAN address and SRV/A record hints for your domain.
- **Management:** live console with commands, restart button, auto-restart after a crash, enable/disable/remove mods.
- **Friendly settings:** switches, dropdowns and +/- buttons with plain names instead of raw `server.properties`, a coloured MOTD editor with preview, and a server icon picker.
- **Players:** see who's online, view inventories, heal, feed, change game mode, op, kick, ban, message; manage the whitelist, operators and bans.
- **World tools:** one-tap backups (also while running) and restore, reset the Nether or the End (or the whole world with a new seed).
- **Web console on your network:** turn it on and control everything from your PC's browser at `http://<phone-ip>:8080`, protected by a PIN.
- **Stays alive:** the server runs as a foreground service with a wake lock and Wi‑Fi lock, and the app helps you turn off battery optimisation.

## Requirements

- 64-bit ARM Android phone (`arm64-v8a`) running Android 8.0 or newer. That covers practically every phone from 2017 onwards.
- At least 4 GB of phone RAM. Modded servers want 6 GB or more.
- Install the APK from [Releases](../../releases). Android will warn that the app was "built for an older version of Android". This is expected, see [Why targetSdk 28?](#why-targetsdk-28).

## How it works

| Piece | Source |
|---|---|
| Server jars | Mojang piston-meta, PaperMC Fill v3, Purpur API, Fabric meta, Forge and NeoForge Maven (installer runs on-device) |
| Java runtime | Termux OpenJDK builds, which are compiled against Android's bionic libc and repacked by [`scripts/build_jre_bundle.py`](scripts/build_jre_bundle.py) |
| playit agent | `playitd` cross-compiled for Android by the [Runtimes workflow](.github/workflows/runtimes.yml) |
| frp | Official `frp_*_android_arm64` builds from [fatedier/frp](https://github.com/fatedier/frp) |
| Mods | Modrinth API v2, CurseForge Core API |

Java and playitd are published as assets of the `runtimes` GitHub release (`runtimes.json` lists them with SHA-256 checksums). The app downloads them on first use.

### Why targetSdk 28?

Since Android 10, apps that target API 29 or newer can't execute binaries they downloaded. AtrixxNode has to run `java`, `playitd`, and `frpc`, so it targets API 28, the same approach Termux uses. That's allowed for apps distributed outside Google Play. It is also why AtrixxNode isn't on Google Play.

## Building

```bash
# Android Studio (or JDK 17+ and the Android SDK)
./gradlew :app:assembleDebug
```

Optional secrets in `local.properties` (never commit them):

```properties
curseforge.apiKey=...        # enables CurseForge search (or put it in curse_api.txt)
atrixx.githubRepo=owner/AtrixxNode   # where the app looks for runtimes.json
```

Run the live API tests: `./gradlew :app:testDebugUnitTest -Pliveapi`

### First-time GitHub setup

1. Add these repository secrets: `CURSEFORGE_API_KEY`, `ATRIXX_KEYSTORE_BASE64` (the `.jks` encoded with base64), `ATRIXX_KEYSTORE_PASSWORD`, `ATRIXX_KEY_ALIAS`, and `ATRIXX_KEY_PASSWORD`.
2. Run **Actions → Runtimes → Run workflow** once. This publishes Java and playitd to the `runtimes` release.
3. Push a tag such as `v0.1.0`. The **Build** workflow then creates a GitHub release with a signed APK.

## Licenses

AtrixxNode is GPL-3.0. Bundled or downloaded components keep their own licenses: playit-agent (BSD-2-Clause), frp (Apache-2.0), OpenJDK (GPLv2 with Classpath Exception), OkHttp, Apache Commons Compress, XZ for Java, and Jetpack Compose (Apache-2.0). Minecraft server software is downloaded from its official sources, and you must accept the [Minecraft EULA](https://aka.ms/MinecraftEULA).

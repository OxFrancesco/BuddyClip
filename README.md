# BuddyClip

BuddyClip shares one clipboard between your Linux computer and your Android phone over your local network or Tailscale. Devices connect directly with no account and no central server. See [clip.buddytools.org](https://clip.buddytools.org).

This app is experimental. BuddyClip implements its encryption in Blood, and nobody has audited it.

## What you can do

Copy text or a picture on Linux and paste it on your phone.

From Android, you can send items to your computer in five ways:
- Share text, pictures or files to BuddyClip from any app.
- Select text anywhere and choose BuddyClip.
- Tap the "Share" button on the permanent notification to share your clipboard without opening the app.
- Tap the "Send clipboard" Quick Settings tile.
- Hold a picture, file or clip inside the app and drag it off the side of the screen.

When you drag an item off the phone screen, a beam of coral dots carries it to the top of your laptop screen. Text and pictures land on your clipboard ready to paste. Other files save to Downloads and land on your clipboard so you can paste them too.

From Linux, run `buddyclip beam FILE` to send a file to your phone. Files save to Downloads, and pictures go to the phone's clipboard. Each item can be up to 16 MB.

Photos you send from the phone are resized to at most 2048 pixels, so they arrive faster. Choose a photo under Files to send the original. If the connection drops, a transfer continues where it stopped.

BuddyClip uses Bluetooth to detect nearby paired devices and show the closest one as your target in the Android app. To turn Bluetooth off on Linux, add `bluetooth = false` to `~/.config/buddyclip/config.toml`.

When your devices are on the same local network over Wi-Fi or cable, they connect directly. Tailscale stays connected behind the local connection and takes over when they are on different networks or the local connection drops. A transfer continues where it stopped when the route changes. You still need Tailscale to pair and across different networks, though paired devices on the same network also work while Tailscale is off if their local addresses have not changed since they last talked. Both devices try to connect to each other on TCP port 9455, so a firewall on one device is not a problem. `buddyclip status` shows whether each device is connected over the local network or Tailscale. To make a Linux computer use only Tailscale, set `bind_ip` to its Tailscale address in `~/.config/buddyclip/config.toml`.

## Requirements

- Tailscale running on both devices under the same account.
- Linux on Wayland with `wl-clipboard`, an Intel, AMD or ARM CPU, and glibc 2.34 or newer. Use a desktop such as Hyprland, Sway or KDE Plasma. GNOME is not tested. Version 0.2 drops X11 support.
- Android 9 or later on ARM64.

BuddyClip does not support Mac or iPhone yet.

## Install

On Linux, install the binary and pair your devices:

```bash
curl -fsSL https://clip.buddytools.org/install | bash
buddyclip pair
```

The first `buddyclip pair` creates your key, installs and starts the systemd user service so BuddyClip launches with your desktop, and prints a QR code.

On Android, download [BuddyClip.apk](https://github.com/OxFrancesco/BuddyClip/releases/latest/download/BuddyClip.apk), open the app, and tap "Scan a code from another device" to scan the QR code on your computer.

## Update from 0.1

On Linux, run the installer again. It restarts the service. Your key and pairing stay in place.

On Android, uninstall 0.1, install 0.2, and scan the QR code again. Android blocks installing 0.2 over 0.1 because 0.1 releases used throwaway signing keys. Starting with 0.2, releases share one permanent key so future updates install normally.

Version 0.2 still syncs clipboards with 0.1.x devices, while the beam only works between 0.2 devices.

## Tailscale access rules

If a device has a Tailscale tag, allow TCP port 9455 to your other devices in your Tailscale access controls.

## Commands

| Command | Action |
| --- | --- |
| `buddyclip pair` | Set up this computer and show the pairing QR code |
| `buddyclip install-service` | Install and start the systemd user service |
| `buddyclip daemon` | Run the service in the foreground |
| `buddyclip status` | Show this device and connected devices |
| `buddyclip copy [TEXT]` | Copy text or piped input to every device |
| `buddyclip paste` | Print the newest item |
| `buddyclip history` | List recent items |
| `buddyclip clear` | Clear history on every device |
| `buddyclip beam [FILE] [--to NAME]` | Send a file or the newest clip to one device |
| `buddyclip demo` | Play the beam animation on this screen |

## Security

Every connection runs an X25519 key exchange authenticated with your shared 256-bit key and BLAKE3, then encrypts frames with XChaCha20-Poly1305. Local network and Tailscale connections use the same encryption. BuddyClip accepts connections only from Tailscale addresses and from private addresses on the same local network. It never accepts public addresses, and a device without your key cannot connect.

History holds up to 25 items in memory. BuddyClip skips clips that password managers mark as private. On Android, the app encrypts your key with the Android Keystore.

Nobody has audited the Blood encryption code in `blood/core`, so treat BuddyClip as experimental.

## Build from source

BuddyClip 0.2 uses [Blood](https://github.com/anomalyco/blood) 0.0.19.

- `blood/core` contains encryption, protocol and beam code.
- `blood/linux` contains the Linux service and command line tool.
- `blood/android` contains the engine for Android.
- `android` contains the Kotlin and Compose app.
- `crates` keeps the old Rust 0.1 code for reference and tests.
- `docs` contains the website.

Build the Linux binary with Blood 0.0.19:

```bash
cd blood && blood build linux -o buddyclip
```

Build the Android APK with Blood 0.0.19, Android SDK, NDK 29 and Java 21:

```bash
./scripts/build-apk.sh
```

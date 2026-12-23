BuddyClip 0.2.0 lets you drag pictures, files and clips off your phone screen straight onto your Linux desktop, detects nearby paired devices over Bluetooth, and sets up Linux in one command. This release is experimental, and nobody has audited the Blood encryption code.

## What is new

- Hold a picture, file or clip in the Android app and drag it off the side of the screen to send it as a beam of coral dots that lands at the top of your laptop screen. Text and pictures go to your clipboard, and other files save to Downloads ready to paste.
- Run `buddyclip beam FILE` on Linux to send a file to your phone. Files save to Downloads, and pictures go to the clipboard. Each item can be up to 16 MB.
- BuddyClip detects nearby paired devices over Bluetooth and picks the closest one in the Android app. Set `bluetooth = false` in `~/.config/buddyclip/config.toml` to turn Bluetooth off on Linux.
- The first `buddyclip pair` creates your key, installs and starts the systemd user service, and prints the QR code in one step.
- Version 0.2 drops X11 support. Linux requires Wayland and `wl-clipboard` on a desktop such as Hyprland, Sway or KDE Plasma. GNOME is not tested.

## Update from 0.1

On Linux, run the installer again. It restarts the service, and your key and pairing stay in place:

```bash
curl -fsSL https://raw.githubusercontent.com/OxFrancesco/BuddyClip/main/install.sh | bash
```

On Android, uninstall 0.1, download [BuddyClip.apk](https://github.com/OxFrancesco/BuddyClip/releases/latest/download/BuddyClip.apk), install it, and tap "Scan a code from another device" to pair again. Android blocks installing 0.2 over 0.1 because 0.1 releases used throwaway signing keys. Starting with 0.2, releases share one permanent key so future updates install normally.

Version 0.2 still syncs clipboards with 0.1.x devices. The beam only works between 0.2 devices.

## Install and requirements

New Linux installs need `curl -fsSL https://raw.githubusercontent.com/OxFrancesco/BuddyClip/main/install.sh | bash` followed by `buddyclip pair`. Both devices need Tailscale on the same account.

Version 0.2.0 replaces the Rust engine and Linux app with [Blood](https://github.com/anomalyco/blood) 0.0.19. Linux binaries run on Intel, AMD and ARM with glibc 2.34 or newer, and the Android APK runs on ARM64 with Android 9 or later.

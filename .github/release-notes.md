This release adds direct local network connections alongside Tailscale and includes the transfer fixes from 0.2.1, which was never released publicly.

### Local network and Tailscale

- Devices on the same Wi-Fi or cable network now connect directly with the same encryption as Tailscale.
- Tailscale stays connected behind the local connection and takes over when devices are on different networks or the local connection drops. A transfer continues where it stopped when the route changes.
- You still need Tailscale to pair and across different networks. After pairing, devices on the same network also work while Tailscale is off if their local addresses have not changed since they last talked.
- Both devices try to connect to each other on TCP port 9455, so a firewall on one device is not a problem.
- BuddyClip accepts connections only from Tailscale addresses and private addresses on the same local network. It never accepts public addresses, and a device without your key cannot connect.
- Set `bind_ip` to a computer's Tailscale address in `~/.config/buddyclip/config.toml` to use only Tailscale on that computer.
- `buddyclip status` shows whether each device is connected over the local network or Tailscale.

### Android and transfers

- The permanent Android notification has a "Share" button again to share your clipboard without opening the app.
- BuddyClip resizes photos sent from the phone to at most 2048 pixels so they arrive faster. Choose a photo under Files to send the original.
- The phone shows transfer progress.
- Interrupted transfers continue where they stopped instead of losing the photo as in 0.2.0.
- Photos that take longer than 30 seconds still reach the clipboard.

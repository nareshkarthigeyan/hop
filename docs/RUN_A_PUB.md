# Run a Hop pub

One command, on any always-on computer:

**Mac, Linux, Raspberry Pi** (Terminal):

```sh
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | sh
```

**Windows** (PowerShell, *Run as administrator*):

```powershell
irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1 | iex
```

**Docker** (from a checkout of this repository):

```sh
docker build -f crates/hop-pub/Dockerfile -t hop-pub .
docker run -d --name hop-pub --restart unless-stopped -p 7777:7777/udp -v hop-pub:/data hop-pub
```

That's it. The installer downloads the latest release for your system,
checks it against the release's `SHA256SUMS`, installs `hop-pub` and the `hop`
command-line tool, sets the pub up as a service that starts at boot and
restarts if it stops, starts it with a fresh identity, and prints its status,
its invite code and where its logs are. Run the same command again to update;
the identity and data are kept.

## What a pub is

A pub is an always-on Hop node. It keeps copies of its members' feeds and
images and hands them to members' phones whenever they come online, so posts
arrive even while their author's phone is off.

- **Zero configuration.** A new pub joins the default pubs listed in
  [`pubs.json`](../pubs.json), so it shows up in their pub directory and
  phones find it on their own. Anyone may join it by its node id (open joins).
- **It can't read or forge.** Private messages are end-to-end encrypted and
  every post is signed by its author; a pub only stores and forwards.
- **It doesn't merge networks.** Clients ignore a pub's follows when working
  out who is one or two hops away, so joining a pub never connects its members
  to each other's friends.
- **No port forwarding, domain or static IP needed.** The pub is reached by its
  key, through a direct connection when possible and through iroh's public
  relays otherwise.

## Requirements

| | |
|---|---|
| Systems | Linux x86_64 / arm64 / armv7 (any distribution; static binaries), macOS 11+ (Apple silicon or Intel), Windows 10/11 or Server 2016+ (x86_64; ARM64 runs it under emulation) |
| Raspberry Pi | Pi 2, 3, 4, 5 or Zero 2 with Raspberry Pi OS Lite (64-bit recommended). Pi Zero/1 (ARMv6) aren't supported |
| Memory | ~50 MB idle |
| Disk | text is a few KB per post; images take most of the space (2 GB image cache by default) |
| Network | outbound internet. Inbound **UDP 7777** is optional (faster direct connections) |

## Ports

The pub listens on **UDP 7777** (QUIC). Opening it is optional: without it the
pub works through the relays, with a little more latency. To open it:

- Home: forward UDP 7777 on the router to the pub's machine.
- Linux firewall: `sudo ufw allow 7777/udp` (or `firewall-cmd --add-port=7777/udp --permanent && firewall-cmd --reload`).
- Windows: the installer adds the firewall rule `HopPub-UDP-7777` itself.
- macOS: if the application firewall is on, allow incoming connections for
  `/usr/local/bin/hop-pub` in System Settings → Network → Firewall → Options.
- Cloud: an inbound UDP 7777 rule in the security group / firewall (below).

No TCP ports are needed.

## Where things are

| | Linux | macOS | Windows | Docker |
|---|---|---|---|---|
| Binaries | `/usr/local/bin/hop-pub`, `hop` | `/usr/local/bin/hop-pub`, `hop` | `%ProgramData%\Hop\bin` | in the image |
| Data + identity | `/var/lib/hop-pub` | `/usr/local/var/hop-pub` | `%ProgramData%\Hop\pub-data` | volume `hop-pub` → `/data` |
| Logs | journal (`journalctl -u hop-pub`) | `/usr/local/var/log/hop-pub.log` | `%ProgramData%\Hop\logs\hop-pub.log` | `docker logs hop-pub` |
| Settings | `/etc/hop-pub.env` | the LaunchDaemon plist (re-run the installer) | re-run the installer | `-e` / `docker-compose.yml` |
| Service | systemd unit `hop-pub`, user `hop` | LaunchDaemon `social.hop.pub`, runs as the installing user | scheduled task `\Hop\Hop pub`, runs as LOCAL SERVICE | `--restart unless-stopped` |

**Back up `identity.key`** in the data folder. It *is* the pub: if it is lost,
members have to join a new pub. Everything else in the folder can be rebuilt.

## Everyday use

### Linux (and Raspberry Pi)

| Task | Command |
|---|---|
| Status | `systemctl status hop-pub` |
| Logs | `journalctl -u hop-pub -f` |
| Invite code | `journalctl -u hop-pub -o cat \| grep -o 'hop1\.[a-z0-9]*' \| tail -1` |
| Restart | `sudo systemctl restart hop-pub` |
| Change name / flags | edit `/etc/hop-pub.env`, then restart |
| Update | run the one-liner again |
| Uninstall | `curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \| sh -s -- --uninstall` (add `--purge` to delete the data and identity too) |

No systemd (Alpine, containers, some NAS systems)? The installer puts the
binaries in place and prints the command to start the pub in the background,
plus an OpenRC service file when OpenRC is present.

### macOS

| Task | Command |
|---|---|
| Status | `sudo launchctl print system/social.hop.pub \| grep -E 'state\|pid'` |
| Logs | `tail -f /usr/local/var/log/hop-pub.log` |
| Invite code | `grep -o 'hop1\.[a-z0-9]*' /usr/local/var/log/hop-pub.log \| tail -1` |
| Restart | `sudo launchctl kickstart -k system/social.hop.pub` |
| Stop until next boot | `sudo launchctl bootout system/social.hop.pub` (start again: `sudo launchctl bootstrap system /Library/LaunchDaemons/social.hop.pub.plist`) |
| Change name / flags | re-run the one-liner with `HOP_PUB_NAME` / `HOP_PUB_ARGS` (below) |
| Update | run the one-liner again |
| Uninstall | `curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \| sh -s -- --uninstall` (add `--purge` to delete the data and identity too) |

The log file grows by roughly 100 MB a year; empty it any time with
`: > /usr/local/var/log/hop-pub.log`. Keep the Mac from sleeping
(System Settings → Energy → *Prevent automatic sleeping*) if it is the pub.

### Windows

| Task | Command (PowerShell as administrator) |
|---|---|
| Status | `Get-ScheduledTask -TaskPath '\Hop\'; Get-Process hop-pub` |
| Logs | `Get-Content -Wait -Tail 20 $env:ProgramData\Hop\logs\hop-pub.log` |
| Invite code | `Select-String 'hop1\.[a-z0-9]+' $env:ProgramData\Hop\logs\hop-pub.log \| Select-Object -Last 1` |
| Restart | `Stop-ScheduledTask -TaskPath '\Hop\' -TaskName 'Hop pub'; Start-ScheduledTask -TaskPath '\Hop\' -TaskName 'Hop pub'` |
| Change name / flags | re-run with `-Name` / `-PubArgs` (below) |
| Update | run the one-liner again |
| Uninstall | `& ([scriptblock]::Create((irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1))) -Uninstall` (add `-Purge` to delete the data, identity and logs too) |

The log rolls over to `hop-pub.log.1` at 10 MB.

### Docker

| Task | Command |
|---|---|
| Status | `docker ps -f name=hop-pub` |
| Logs | `docker logs -f hop-pub` |
| Invite code | `docker logs hop-pub 2>&1 \| grep -o 'hop1\.[a-z0-9]*' \| tail -1` |
| Update | rebuild the image, then `docker rm -f hop-pub` and the same `docker run` (the volume keeps the identity) |
| Back up identity | `docker run --rm -v hop-pub:/data -v "$PWD":/out alpine cp /data/identity.key /out/` |
| Uninstall | `docker rm -f hop-pub` (and `docker volume rm hop-pub` to delete the data and identity) |

With Compose: `docker compose up -d` in the repository uses
[`docker-compose.yml`](../docker-compose.yml). The image is built for
linux/amd64, arm64 and arm/v7 (`docker buildx build --platform
linux/amd64,linux/arm64,linux/arm/v7 -f crates/hop-pub/Dockerfile .`); to
package a downloaded release instead of compiling, add
`--build-arg SOURCE=release --build-context release=/path/to/release-folder`.

## Settings

| Flag | Environment | Default | Meaning |
|---|---|---|---|
| `--name` | `HOP_PUB_NAME` | `Hop pub` | display name |
| `--listen` | `HOP_PUB_LISTEN` | `0.0.0.0:7777` | UDP address to listen on |
| `--data-dir` | `HOP_PUB_DIR` | `./hop-pub-data` | identity + database (the services set this) |
| `--invite-only` | `HOP_PUB_INVITE_ONLY` | off | only people with the invite code may join |
| `--no-default-pubs` | `HOP_PUB_NO_DEFAULT_PUBS` | off | don't join the default pubs (not listed in their directory) |
| `--max-members` | `HOP_PUB_MAX_MEMBERS` | `100000` | most members accepted |
| `--pub CODE` | `HOP_PUB_PEERS` | | extra pubs to join (repeatable / comma-separated) |
| `--image-cache-mb` | `HOP_PUB_IMAGE_CACHE_MB` | `2048` | members' images kept, oldest evicted first |
| `--max-inbound` | `HOP_PUB_MAX_INBOUND` | `512` | simultaneous inbound connections |
| `--relay` | `HOP_PUB_RELAY` | `default` | `default` (public iroh relays), `none`, or a relay URL |
| `--no-dns`, `--no-mdns` | | off | turn off internet / local-network discovery |
| `--status-every` | | `60` | seconds between status log lines |

`hop-pub --help` lists them all. With the installers:

```sh
# Mac / Linux: name and extra flags (both are remembered for updates)
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \
  | HOP_PUB_NAME="Our pub" HOP_PUB_ARGS="--max-members 200" sh
# a specific release
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | HOP_VERSION=0.2.0 sh
```

```powershell
# Windows
& ([scriptblock]::Create((irm https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.ps1))) -Name "Our pub" -PubArgs "--max-members 200"
```

The release archives (`hop-pub-<version>-<os>-<arch>.tar.gz`, `.zip` for
Windows) also contain the installer: unpack one and run `./install-pub.sh`
(or `.\install-pub.ps1`) to install those exact binaries without downloading.

## A pub in the cloud

Any small VM works: 1 vCPU and 512 MB RAM is plenty (Hetzner CX22, a
DigitalOcean/Linode/Vultr 1 GB droplet, AWS t4g.nano, Oracle Cloud's free
Ampere instance, Google Cloud e2-micro). Use a Debian or Ubuntu image, SSH in
and run the Linux one-liner. Then allow inbound **UDP 7777** in the provider's
firewall:

- AWS: security group inbound rule, Custom UDP, port 7777, source 0.0.0.0/0 (and ::/0).
- Google Cloud: `gcloud compute firewall-rules create hop-pub --allow udp:7777`.
- Oracle Cloud: a security-list ingress rule for UDP 7777, and on the VM
  `sudo iptables -I INPUT -p udp --dport 7777 -j ACCEPT` (their images block it locally too).
- Hetzner / DigitalOcean: a cloud firewall rule for UDP 7777, if you use one.

## A private pub

For a pub only your group uses, that isn't listed anywhere:

```sh
curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \
  | HOP_PUB_NAME="Family" HOP_PUB_ARGS="--invite-only --no-default-pubs" sh
```

(Windows: `-PubArgs "--invite-only --no-default-pubs"`; Docker:
`... hop-pub --invite-only --no-default-pubs`, or `-e HOP_PUB_INVITE_ONLY=true
-e HOP_PUB_NO_DEFAULT_PUBS=true`.)

- `--no-default-pubs`: the pub doesn't join the default pubs, so it isn't in
  their directory and phones don't find it on their own.
- `--invite-only`: people can only join with its invite code, not by node id.

Share the invite code (`hop1....`) the installer printed; members add it in
**Hop → Settings → Network & data → Pubs → Add**.

## Operators of the default pub

The default pub's invite is in `pubs.json`, so every phone uses it. Its
identity must stay the same wherever it runs:

1. **An identity runs on ONE machine at a time.** Two machines with the same
   `identity.key` fork its feed; the pub detects that, logs `FORK` and stops
   publishing. Always stop the old machine before starting the new one.
2. Try it on a Mac first, then stop it there and move it:
   ```sh
   # on the Mac
   curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \
     | HOP_PUB_NAME="Hop" sh -s -- --identity ~/secure/hop-default-identity.key
   # check the logs show the expected invite code, then stop and remove it:
   curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh | sh -s -- --uninstall --purge
   # on the server (only after the Mac is stopped)
   curl -fsSL https://raw.githubusercontent.com/nareshkarthigeyan/hop/main/scripts/install-pub.sh \
     | HOP_PUB_NAME="Hop" sh -s -- --identity /root/hop-default-identity.key
   ```
   Windows: `-Identity C:\path\identity.key`.
3. `--identity` copies the file to the data folder (mode 0600). If a
   *different* identity was there, the old data folder is moved aside to
   `<data>.replaced-<time>` rather than deleted.
4. Keep the identity file offline and backed up; delete copies from machines
   that no longer run the pub (`--uninstall --purge`).

## Building the release

```sh
scripts/build-pub-all.sh 0.2.0 dist/       # all six targets + SHA256SUMS
scripts/make-sums.sh dist/                  # re-run after adding the APK
```

`build-pub-all.sh` needs rustup, zig and cargo-zigbuild (Linux and Windows are
cross-compiled with zig; Linux binaries are static musl) and a Mac for the
macOS targets. `SHA256SUMS` lines are `<sha256>  <filename>`, the format the
Android updater and both installers read. Upload every file in the folder to
the GitHub release; the installers pick `hop-pub-<version>-<os>-<arch>` from
the *latest* release, so it must not be marked as a pre-release or draft.

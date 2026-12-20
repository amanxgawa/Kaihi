# Kaihi

An Android VPN client that provisions your own VPS over SSH and connects to it. There is no
Kaihi server infrastructure: every server it provisions is one you own and gave it root SSH
access to. You can also import VLESS links or an HTTPS subscription URL from a provider's panel;
those servers belong to whoever runs them.

## What it does

1. You give the app an SSH host, port, and either a password or a private key.
2. It detects the server's distro/architecture, downloads and installs
   [Xray-core](https://github.com/XTLS/Xray-core), scans the server's own network neighborhood for
   a masking domain using [RealiTLScanner](https://github.com/XTLS/RealiTLScanner), generates
   fresh REALITY keys on the server itself, writes a config, and starts it as a system service.
3. The app then connects to that server over VLESS + REALITY + XHTTP and routes your device's
   traffic through it.

You can also import `vless://` and `trojan://` links or an HTTPS subscription URL. Kaihi imports
VLESS and Trojan links using REALITY or TLS over TCP, XHTTP or gRPC, and TLS over WebSocket or
HTTPUpgrade; unsupported link types are skipped. Xray JSON subscriptions are imported as one
server per location, using only their server entries; Kaihi keeps its own routing and DNS.
Tapping a `vless://` or `trojan://` link, or sharing a link to Kaihi from another app, opens it in
Kaihi for review before anything is added.

## What it installs on your server

- `/usr/local/bin/xray`, the Xray-core binary, downloaded from
  [XTLS/Xray-core releases](https://github.com/XTLS/Xray-core/releases).
- An `xray` system user and group. The service runs as this user with only the
  `CAP_NET_BIND_SERVICE` capability needed to bind port 443.
- `/usr/local/etc/xray`, owned by `root:xray` with mode 0750, and
  `/usr/local/etc/xray/config.json`, owned by `root:xray` with mode 0640. The config upload
  uses mode 0600 before these final permissions are applied, since it contains the REALITY private
  key.
- A service unit that starts Xray on boot: `/etc/systemd/system/xray.service` on systemd-based
  distros, `/etc/init.d/xray` (OpenRC) on Alpine. These names and paths match the official XTLS
  install script, so a server set up by Kaihi looks like a standard Xray install.
- A temporary copy of [RealiTLScanner](https://github.com/XTLS/RealiTLScanner/releases), used once
  during setup to find a masking domain and deleted afterward (`mktemp -d` + `trap ... EXIT`).
- Any of `ca-certificates`, `curl`, `unzip` and `openssl` that the server lacks, installed with its
  package manager. The "How to remove everything" steps below do not uninstall them.
- On Debian/Ubuntu, `sshguard` blocks an address after repeated failed SSH logins: three wrong
  passwords block it for 2 minutes, with longer blocks for repeat offenders. `unattended-upgrades`
  installs security updates automatically using `/etc/apt/apt.conf.d/20auto-upgrades`, its standard
  config file. Kaihi does not turn on automatic reboots. Other distros do not get these protections
  yet. Advanced users can opt out during setup.

Re-running the setup wizard against the same server overwrites the config and service unit cleanly
and reuses the service account.

## What it downloads, and from where

- **On the server**, during setup: Xray-core and RealiTLScanner release binaries from their GitHub
  Releases pages (exact versions are pinned in `InstallXrayRuntimeCommand`/`ScanSniCommand`).
- **Also from the server**, during setup: `https://api.ipify.org`, to learn its own public IPv4
  address so it can scan the surrounding /24 for a masking domain (`ScanSniCommand`); a few HTTPS
  requests to each candidate masking domain it found nearby, to check it is stable
  (`VerifySniCandidateCommand`); `https://ipinfo.io/country`, falling back to
  `https://ifconfig.co/country-iso`, for the server's country code shown as a flag (optional; a
  failed lookup does not fail the setup, `DetectServerCountryCommand`); and the distro's own
  package mirrors, for the packages listed above. These requests leave from the server, so the
  phone never tells a third party which server it uses.
- **On your phone**, at build time (not runtime): `libv2ray.aar` from
  [2dust/AndroidLibXrayLite releases](https://github.com/2dust/AndroidLibXrayLite/releases), a
  `gomobile bind` wrapper that runs Xray-core in-process. Verified against a pinned SHA-256 before
  the build proceeds (see `downloadLibV2ray` in `app/build.gradle.kts`).
- **On your phone**, at runtime: an HTTPS GET to the provider when you import a subscription, open
  the dashboard with a stale subscription (24-hour default update interval), or refresh manually.
  The request goes directly to the provider, outside the VPN, with `Accept: */*`, a `User-Agent`,
  and `x-hwid`: a random 32-character hex value generated per subscription and stored locally.
  Sending `x-hwid` is on by default; you can turn it off in advanced mode.
  Kaihi first asks as `Happ/3.0`, because panels send the Xray JSON format, which
  lists more servers, only to clients they recognise; if the answer is not Xray JSON, it asks again as
  `Kaihi/<version>`. A custom `User-Agent` set in advanced mode replaces both. It follows at most
  three HTTPS redirects and reads at most 1 MiB. Kaihi sends no real device identifiers, device
  model or OS headers (`x-device-os`, `x-ver-os`, `x-device-model`), or cookies.

Supported server distros: Debian/Ubuntu, RHEL/Fedora/Alma/Rocky, Arch, Alpine.

## How to remove everything

On the server:

```sh
# systemd (Debian/Ubuntu, RHEL family, Arch)
systemctl disable --now xray.service
rm -f /etc/systemd/system/xray.service

# OpenRC (Alpine)
rc-service xray stop
rc-update del xray default
rm -f /etc/init.d/xray

# either way
rm -rf /usr/local/bin/xray /usr/local/etc/xray

# Debian/Ubuntu: the default protections
systemctl disable --now sshguard; apt-get purge -y sshguard
rm -f /etc/apt/apt.conf.d/20auto-upgrades    # only if you want automatic updates off

# remove the service account
userdel xray 2>/dev/null; groupdel xray 2>/dev/null        # most distros
deluser xray 2>/dev/null; delgroup xray 2>/dev/null        # Alpine
```

`20auto-upgrades` is the package's standard file and may have existed before Kaihi; Ubuntu turns
`unattended-upgrades` on by default. Keep the file if you want automatic security updates.

On your phone: uninstall the app. Profiles, including subscription URLs, are stored encrypted
locally (Android Keystore-backed). The phone contacts subscription providers directly when
importing or refreshing; there is no account or Kaihi server-side state to clean up.

## Building it

```sh
git clone --recurse-submodules github.com/amanxgawa/Kaihi.git
```

`hev-socks5-tunnel` is a git submodule (native tun2socks), so the `--recurse-submodules` flag matters,
or run `git submodule update --init --recursive` after a plain clone. Open in Android Studio with
the NDK installed (SDK Manager), then run the `app` module. Requires `minSdk` 26.

## Security notes

- SSH host keys are verified trust-on-first-use: the first connection's fingerprint is shown for
  you to confirm, then pinned for future connections against that host.
- REALITY keys and the SSH host fingerprint are generated/verified live during setup, never
  hardcoded or reused across servers.
- Local storage of anything sensitive (SSH trust, saved connection profiles) is encrypted via the
  Android Keystore.
- Settings has an "Apps outside VPN" list in both modes. Apps you select bypass the tunnel on the
  next connect; their traffic goes directly to the local network and ISP. The list stays on your
  device and contains launchable apps returned by Android.
- Settings has a "Bypass my country" toggle in both modes, on by default. It sends domestic sites
  and IPs in supported regions directly outside the tunnel so local services keep working. Turning
  it off sends all traffic through the VPN on the next connect.
- The local network and ISP can see the hostname of a subscription provider when the phone fetches
  or refreshes that subscription outside the VPN.
- Subscription URLs are credentials: they are encrypted locally, never logged, and sharing one
  requires confirmation.

Kaihi is pre-1.0 and has not been independently audited. Read the code before trusting it with
anything where getting it wrong has real consequences.

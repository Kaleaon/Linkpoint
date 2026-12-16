# Linkpoint Viewer for Android

The new version of Linkpoint — a native Android viewer for Second Life and
OpenSimulator. This repository is the new version's home (created
2026-11-25); the code trunk is the `android-kotlin/` project imported from
`Kaleaon/React-Linkpoint` (see `docs/PROVENANCE.md` for exactly what came
from where).

[![Latest release](https://img.shields.io/github/v/release/Kaleaon/Linkpoint-Android?label=latest%20release)](https://github.com/Kaleaon/Linkpoint-Android/releases/latest)

[Download the latest release](https://github.com/Kaleaon/Linkpoint-Android/releases/latest) · [All releases](https://github.com/Kaleaon/Linkpoint-Android/releases)

**Requires Android 10 (API 29) or newer** (minSdk 29).

## Stack

- **Kotlin** — the whole app; the protocol core is pure JVM with no Android
  dependencies
- **Jetpack Compose** — UI, driven entirely by design-system tokens
- **Filament** — renderer (SL PBR is glTF metallic-roughness, Filament's
  native model); `.mat` sources in `materials/`, compiled `.filamat` in
  `app/src/main/assets`
- **OpenXR** — the only VR path (no Cardboard/GVR); XR-shaped view
  management from v1, the OpenXR spike is the first post-v1 milestone
- **WebRTC** — voice, via the `ProvisionVoiceAccountRequest` /
  `VoiceSignalingRequest` caps (no Vivox)
- **64-bit** throughout; no project C++ — modern viewer features are
  implemented fresh in Kotlin from the official viewer / Firestorm /
  Alchemy / Kokua as specs

Filament version note: this tree pins Filament 1.81.0 (upgraded from 1.53.4;
all 13 `.filamat` assets recompiled with the 1.81.0 `matc`). Its matc and
runtime must match, because materials are shared with the web renderer —
the web renderer still pins 1.53.4, so the shared `sky`/`water`/`terrain`
materials must be rebuilt there with the 1.81.0 matc (or the web runtime
upgraded) before the two trees share material sources again.

## Get the app

This repo publishes itself: `.github/workflows/publish.yml` runs on a 6-hour
schedule (`0 */6 * * *`, plus manual `workflow_dispatch`) to test, build, and
release `main` automatically whenever non-docs changes land since the latest
release. The newest installable APK is always on the
[latest release](https://github.com/Kaleaon/Linkpoint-Android/releases/latest) —
download `Linkpoint-<version>.apk` and open it on your device (Android
8.0 / Oreo or newer); builds install over each other. See `docs/AUTO-PUBLISH.md` for how it works.
The app also checks GitHub for a newer release at launch (at most once
every six hours) and offers an in-app update — download with size/SHA-256
verification, then a hand-off to the system installer — and Settings has
a manual "Check for updates". The in-app install step has not yet been
exercised on a physical device.

## Design authority

`Kaleaon/linkpoint-design` is the single source of truth for layout
geometry and Ktheme colour — no screen hardcodes what a token owns. The
new-version design study (2026-11-25) that this repo executes is copied at
`docs/NEW-VERSION-DESIGN.md`; its DECIDED list governs, its OPEN list is
Joe's calls.

## Status

- Verified end-to-end against **real OpenSim 0.9.3**: login (incl. MFA),
  teleports, region crossing, chat/IM, inventory, sounds, and a
  15,000-object OAR stress run; the JPEG2000 decoder is bit-exact against
  OpenJPEG. **214 core tests.**
- **Running against Second Life** (first live-grid login Nov 28, 2026) and
  **on physical devices**: the published APKs are in the hands of several
  testers, who report the app — the Filament 3D view included — works well.
- **Local Region** is an experimental, single-region simulator hosted by the
  Android app. It supports Linkpoint login, a fixed terrain and starter prims,
  nearby chat, and a small starter inventory. Resident names and inventory
  identities persist on the host device. LAN sharing uses an invite code and
  is limited to the same private network; it is not internet hosting.
  General OpenSim scripts, physics, user-built content, and region crossings
  are not implemented yet.

To host it, open **Settings & appearance → Your Local Region**, enable the
region, and choose **Device only** or **Share on Wi-Fi/LAN**. On the host,
select **On-device Local Region** from the login screen's grid list. In LAN
mode, send visitors the displayed login URL and invite code; they add the URL
as a custom grid and enter the code as their password. The code is shared
rather than tied to individual accounts, so anyone who knows it can choose a
resident name. Hosting uses plain HTTP and UDP, so only share it on a trusted
local network. The foreground notification must remain active while visitors
are connected.

## Layout

```
core/       pure JVM library: protocol, decoders, geometry, session state, local-grid server
app/        Android app: Compose UI, Filament renderer, foreground services, local-grid controls
mockgrid/   JVM fake grid used only by protocol tests; not bundled in the app
materials/  Filament material sources (.mat)
scripts/    reproducible slim import-build (< 1,000 files) and separated test-suite export scripts
tools/      OpenJPEG fixture generator, environment-test reference script
docs/       provenance, the new-version design, slim import-build guide, the imported README
```

For external workspace importers with a 1,000-file limit, see
`docs/IMPORT-BUILD.md` for the automated `import-build` (< 1,000 files) and
`tests-only` companion branches.

The README that shipped with the imported tree is preserved verbatim at
`docs/android-kotlin-README.md` — it is the detailed build/test/status
reference (paths inside it refer to the old `android-kotlin/` location).

## Sibling projects

- `Kaleaon/linkpoint-design` — design authority (layout packs, Kthemes)
- `Kaleaon/React-Linkpoint` — the React/TypeScript web companion and the
  origin of this repo's trunk
- `Kaleaon/Linkpoint-Apple` — Linkpoint for Apple platforms (founding repo)
- `Kaleaon/Linkpoint` — the earlier umbrella repo (Rust/Tauri overhaul,
  archived direction; its boundary patterns were adopted, its core was not)

## Licence

MIT — see `LICENSE`. Second Life is a trademark of Linden Lab; this
project is not affiliated with or endorsed by Linden Lab.

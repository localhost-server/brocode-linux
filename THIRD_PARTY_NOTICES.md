# Third-Party Open-Source Software Notices

BroCode Linux (`dev.brocode.terminal`) source code is licensed under the **Apache License 2.0** (`LICENSE`). Distributed Android APKs bundle or link third-party open-source components governed by their respective licenses (including copyleft GPLv2/LGPLv3 binaries):

1. **Terminal Emulator & TerminalView Libraries (`0.118.1`)**
   - Copyright (c) Fredrik Fornwall & Contributors
   - License: **Apache License 2.0**
     - `https://github.com/termux/termux-app/blob/master/terminal-emulator/LICENSE.md`
     - `https://github.com/termux/termux-app/blob/master/terminal-view/LICENSE.md`

2. **PRoot (`lib_proot*.so`, `lib_loader*.so`) & `libtalloc` (`lib_talloc2*.so`)**
   - Copyright (c) PRoot Contributors / Samba Team (`talloc`)
   - License: **GNU General Public License v2.0 or later (`GPL-2.0-or-later`)** (`https://github.com/termux/proot`, upstream `https://github.com/proot-me/proot`) and **GNU Lesser General Public License v3.0 or later (`LGPL-3.0-or-later`)** (`https://talloc.samba.org/`)
   - Written Source Offer (GPLv2 §3(b) / LGPLv3 §4): Complete corresponding source code and build scripts for the bundled PRoot and `libtalloc` binaries are available from the upstream repositories above or upon request via GitHub Issues at `https://github.com/localhost-server/brocode-linux/issues`.

3. **BusyBox (`lib_busybox.so`, v1.36.1.1 — topjohnwu build)**
   - Copyright (c) Erik Andersen, Denys Vlasenko, topjohnwu, and BusyBox Contributors
   - License: **GNU General Public License v2.0 (`GPL-2.0-only`)** (`https://busybox.net/license.html`)
   - Corresponding Source: `https://github.com/topjohnwu/ndk-busybox` (upstream `https://git.busybox.net/busybox/`).

4. **Ubuntu 24.04.5 LTS Base Rootfs (`arm64`)**
   - Unmodified official Ubuntu Base image downloaded directly on first launch from Canonical Ltd. (`https://cdimage.ubuntu.com/ubuntu-base/releases/24.04.5/release/ubuntu-base-24.04.5-base-arm64.tar.gz`) and verified against its pinned SHA-256 digest before extraction.
   - Trademark Notice: "Ubuntu" is a registered trademark of Canonical Ltd. BroCode Linux is an independent project and is not affiliated with or endorsed by Canonical Ltd.

5. **Android Jetpack, Compose, Material 3 & Kotlin Standard Library**
   - Copyright (c) Google LLC / JetBrains s.r.o.
   - License: **Apache License 2.0** (`https://www.apache.org/licenses/LICENSE-2.0`)

6. **Google Antigravity CLI (`agy`)**
   - Optional developer CLI downloaded directly at runtime from official Google release servers (`https://antigravity.google/cli/install.sh`); not redistributed in this repository.
   - Trademark Notice: "Google" and "Antigravity" are trademarks of Google LLC. BroCode Linux is an independent project and is not affiliated with or endorsed by Google LLC.

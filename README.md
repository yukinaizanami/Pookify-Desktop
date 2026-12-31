<p align="center">
  <img src="docs/assets/pookify-banner.jpg" alt="Pookify Desktop" width="380" />
</p>

<h1 align="center">Pookify Desktop</h1>
<p align="center">
  Sakura-themed open-source music player for <strong>Linux (.AppImage)</strong>, <strong>Windows (.exe)</strong> &amp; <strong>macOS (.dmg)</strong><br />
  By <strong>Yukina Izanami</strong> · <a href="https://kinioto-anime.com/en/">Green Yuri</a> · <a href="https://github.com/yukinaizanami/Pookify-Desktop">GitHub</a> · <a href="https://github.com/yukinaizanami/Pookify-Desktop/releases">Releases</a> · <a href="https://www.instagram.com/yukinaizanami">@yukinaizanami</a> · <a href="https://buymeacoffee.com/yukinaizanami">Buy Me a Coffee</a>
</p>

---

## ✨ Features

- **Sakura Base Theme & Custom Hex** — Auto mode (follows song cover art) or Manual (`#HEX` colour code), with custom Pookify icon (`pookify.png` & multi-size `pookify.ico`).
- **Ad-Free Streaming, Local Music & FLAC Playback** (via `libvlc` + Media keys / MPRIS).
- **Synced Lyrics, 10-Band EQ, AutoEQ, Scrobbling, Pookify Together & Spotify Import**.
- **Automated Releases** — GitHub Actions workflow ([build-pookify.yml](.github/workflows/build-pookify.yml)) builds **Linux `.AppImage`**, **Windows `.exe`**, and **macOS `.dmg`**.

---

## 📸 Screenshots

> _Replace these placeholders with fresh Pookify Desktop screenshots after running `Pookify.AppImage` or `Pookify.exe`._

| Home | Now Playing & Audio | Lyrics |
| :---: | :---: | :---: |
| _Coming soon — add `docs/assets/pookify-desktop-home.png`_ | _Coming soon — add `docs/assets/pookify-desktop-player.png`_ | _Coming soon — add `docs/assets/pookify-desktop-lyrics.png`_ |

---

## 🛠️ Build From Source

### Linux (`.AppImage`)
```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
./gradlew :app:createDistributable
bash packaging/linux/build-appimage.sh
```

### Windows (`.exe`)
```powershell
.\gradlew.bat :app:packageExe
```

---

### macOS (`.dmg`)
```bash
./gradlew :app:packageDmg
```

## ☕ Support & Links

- **GitHub:** [yukinaizanami/Pookify-Desktop](https://github.com/yukinaizanami/Pookify-Desktop)
- **Releases:** [Download Linux, Windows & macOS](https://github.com/yukinaizanami/Pookify-Desktop/releases)
- **Instagram:** [@yukinaizanami](https://www.instagram.com/yukinaizanami)
- **Website (Green Yuri):** [kinioto-anime.com/en/](https://kinioto-anime.com/en/)
- **Buy Me a Coffee:** [buymeacoffee.com/yukinaizanami](https://buymeacoffee.com/yukinaizanami)

---

## 📄 License

Free and open source under the **GNU General Public License v3.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for full license terms and upstream open-source copyright notices.

---

<p align="center">
  <img src="docs/assets/pookify-promo-2.jpg" alt="Pookify Desktop Promo" width="360" />
</p>

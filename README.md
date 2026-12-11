<div align="center">

  # Codespace for Android

  [![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://android.com)
  [![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
  [![Language](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
  [![Open Source](https://img.shields.io/badge/Open%20Source-100%25%20Private-10B981?style=flat-square)](LICENSE)
  [![Version](https://img.shields.io/badge/Release-v1.0.0-22D3EE?style=flat-square)](https://github.com/nayem-48ai)

  <br />

  <img src="assets/banner.png" alt="Codespace for Android Showcase" width="100%" />

</div>

<br />

**Codespace** is a native, 100% open-source Android client for managing GitHub Codespaces over SSH & SFTP with an interactive PTY terminal, dual-pane file bridge, built-in code editor, and automated `.persist` workspace backup & restore.

## Privacy, Security & Open Source

- **Zero Admin / Third-Party Servers**: The app communicates directly with official GitHub endpoints and your own Codespace SSH/SFTP tunnel—never through any developer or third-party backend.
- **No Data Collection**: Zero analytics, zero ads, and zero tracking. Your tokens, SSH keys, and passkeys never leave your device and your own GitHub account.
- **On-Device Encrypted Storage**: Credentials are stored locally using Android Keystore (`EncryptedSharedPreferences`), and `.persist/secrets.enc` snapshots are encrypted with AES-256-CBC (PBKDF2) using your personal passphrase.
- **Fully Verifiable Source**: All code is public in this repository, and official APKs are compiled transparently from this exact source tree.

## How to Connect to GitHub

1. **Sign in with GitHub (Device Flow — Recommended)**
   - Open **Codespace** and tap **Sign in with GitHub**.
   - Tap **Copy Code & Open GitHub**, paste the one-time verification code in your browser, and approve access.
   - Return to the app—your SSH Ed25519 key and Codespaces tunnel are configured automatically.
2. **Or Use a Personal Access Token (PAT)**
   - Tap **Or use Personal Access Token** on the sign-in screen.
   - Generate a GitHub Classic PAT with `codespace`, `repo`, and `write:public_key` scopes, paste it in, and tap **Verify & Sign In**.

## Features

- **GitHub Codespaces Control**: Authenticate via GitHub Device Flow or Personal Access Token, browse repositories, create Codespaces with machine-tier selection, start/stop/restart containers, and switch machine types cleanly.
- **Native SSH & Interactive Terminal**: Tunneled Ed25519 SSH connectivity via JSch and GitHub CLI, full PTY terminal emulator with extra modifier/function keys, pinch-to-zoom font scaling, customizable text colors, and text selection/copy/paste.
- **CLI Agent Launcher Drawer**: Quick-launch and install support for `OpenCode`, `Codex`, `Claude`, and `Gemini` CLI agents directly inside your Codespace session.
- **Dual-Pane SFTP File Manager & Code Editor**: Transfer files and folders between Android storage and remote workspaces, extract/compress archives, preview media externally, and edit remote code/text files in the built-in editor.
- **Automated `.persist` Backup & Restore**: Synchronizes `.devcontainer` persistence hooks so shell configs, CLI installations, databases, and AES-256 encrypted secrets (`CODESPACE_PERSIST_KEY`) survive Codespace rebuilds and shutdowns.

## Requirements

- Android 8.0+ (API 26+)
- GitHub account with Codespaces access

## Developer

- **Name**: Tarikul Islam (MD Tarikul Islam Naim)
- **GitHub**: [nayem-48ai](https://github.com/nayem-48ai)
- **Telegram**: [@Tnayem48](https://t.me/Tnayem48)
- **Location**: Bangladesh

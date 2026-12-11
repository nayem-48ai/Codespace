<div align="center">

  # Codespace for Android

  [![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://android.com)
  [![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
  [![Language](https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
  [![Version](https://img.shields.io/badge/Release-v1.0.0-22D3EE?style=flat-square)](https://github.com/nayem-48ai)

</div>

**Codespace** is a native Android client for managing GitHub Codespaces over SSH & SFTP with an interactive PTY terminal, dual-pane file bridge, built-in code editor, and automated `.persist` workspace backup & restore.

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

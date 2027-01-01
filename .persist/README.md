# Codespace Persistent State (`.persist/`)

- **Repository Visibility:** Public (AES-256 secret protection enforced)
- **DevContainer + Tools:** `.devcontainer/Dockerfile` (`ubuntu-24.04` with `python3`, `sqlite3`, `openssh-server`, `ca-certificates`, `curl`) + features `sshd:1`, `github-cli:1`, `node:1`, `"remoteUser": "vscode"`, and non-blocking `postStartCommand: "bash .devcontainer/boot.sh"`.
- **Unified Persistence System:** Powered by `.devcontainer/boot.sh`, `restore.sh`, `backup.sh`, `shell-hook.sh`, and `auto-backup-loop.sh` (sync interval: 300s + detached boot, shell-exit, and manual sync).
- **`.persist/home.tar.gz` & `root.tar.gz`:** Full verified archives of `$HOME` (including `~/.local/bin`, `~/.opencode`, `~/.npm-global` + global npm `node_modules`, `~/.nvm`, `~/.cargo/bin`, `~/.bun`, OpenCode `opencode.db` via atomic `sqlite3 .backup`) and `/root`, excluding only caches, Trash, temp files, and sockets.
- **`secrets.enc`:** AES-256-PBKDF2 encrypted auth tokens and private SSH keys (`CODESPACE_PERSIST_KEY`).
- **Isolated Worktree Push:** `backup.sh` commits and pushes `.persist/` via a temporary git worktree + `GIT_INDEX_FILE` to both target branch and `refs/persist/latest` so dirty workspaces never block syncs.

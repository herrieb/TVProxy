# Berrie TV (TVProxy): rules for every session

Read `HANDOVER.md` (section 4: how the user wants you to work) and `docs/STATUS.md` first.

- **Never change a password, key or login unless the user explicitly tells you to.** That includes the Pi and srv01
  accounts (`passwd`, `chpasswd`, `usermod -p`), sudo rules, the website accounts, the LG developer account and every
  API key or token (TMDB, Ollama, OpenSubtitles, the Android signing key). When one looks exposed or weak: tell the
  user and wait for their answer.
- Never put a password or key in a file, a commit, a command line that is logged, or memory.

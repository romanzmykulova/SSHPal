# SSHPal

An Android app for looking after a Linux server from a phone. Two things, nothing else:

- **Terminal.** Tap a server and you are in your own tmux session, with the programs you left open (Claude Code, for
  example). The connection reconnects by itself and returns to the same window. A key row adds what phone keyboards
  lack: Esc, Tab, Shift+Tab, sticky Ctrl and Alt, arrows. A message field takes autocorrection, dictation and
  diacritics; text is selected and copied by touch.
  Every running tmux session has a tab: open it, hide it on the phone, or stop it on the server. One of them can be
  pinned, so the phone keeps its own while the computer uses another. When none runs, the app says so and offers to
  start one. Lines between split panes are pulled with a finger.
  With a real keyboard nothing covers the terminal; Ctrl+Shift+K lists the shortcuts. A mouse scrolls, marks text and
  pulls lines. The second row of keys can be chosen, with keys of one's own. If switched on, a notification says when an
  agent stops or a window rings, over the connection that is open anyway.
- **Monitor.** What is wrong comes first: load, memory, disks, failed units, services you chose, and checks of your own.
  A tap on processor, memory, swap or a disk opens the chart of its past; a finger on the chart shows what was
  busiest at that moment. The past is what was read while the monitor was open, kept until the app is closed.
  Actions open the terminal with the command typed in. You press Enter. For slow performance it shows what work waits
  for (processor, disk, memory), what lies in swap, and MariaDB or MySQL. A saved command that contains
  `systemctl restart <service>` is used instead of the plain one.

Nothing is installed on the server. The monitor reads with ordinary commands over the same SSH connection, only while
its screen is open (opening the terminal takes one reading for the badge).

## Signing in, and a second phone

With a key made or imported in the app, or with a password: the server asks, the password stays in memory until you
disconnect and is never written down. One-time codes are asked for as they come. All servers with their keys can be
saved to one file for another phone; only the password you choose opens it (AES-256-GCM, PBKDF2 with 600,000 rounds).

## How it joins tmux

The phone does not run a plain `tmux attach`. It adds its own session to the group of yours
(`tmux new-session -t yours -s yours-phone-xxxx`): the same windows, but its own current window, so a computer attached
to the same session is not dragged along. tmux still has one size per window, so a window open on both is narrow on the
computer until somebody types there or the phone leaves. The phone's session disappears when the phone does
(`destroy-unattached keep-last`, tmux 3.4 or newer; with older versions one waits for the next visit). No windows are
ever closed by leaving, and a view the phone scrolled back returns to the present. Without tmux the app opens a plain shell, which ends with the connection.

## Checks

A check is a name, a command that only reads, and how to read its answer: exit code, a number with two limits, a text it
must contain, silence, or a list. Templates: CRM site, website, CRM AI engine, PHP, Linux server. A set of checks can be
copied from one phone and pasted on another.

The list is one line per thing, fields separated by tabs, and suits one command that reports on tens of sites:

    ok|info|warn|bad <TAB> name <TAB> detail

## Christmas

From 20 December to 6 January the app dresses up; the settings can keep that on or off. Every server is a cottage whose
windows shine while it is connected, and every bulb over the monitor is something it watches. The scenes are drawn in
code, stand still when animations are off or the phone saves power, and take no room from the terminal.

## Security

- Private keys are encrypted by the Android keystore. They leave the phone only in the encrypted file above, when you
  save it yourself; Android's own backups and transfers never contain them.
- No account, no statistics, no server of ours. The privacy text is in the settings and in `res/raw/privacy.txt`.
- The app asks for a fingerprint or the phone's PIN when opened, and after 3 minutes away.
- A changed host key is a hard stop. Nothing is sent until a person forgets the old key and trusts the new one.
- The app switcher shows no terminal; screenshots are allowed unless switched off in the settings.
  Text copied from the terminal is marked as sensitive.
- `app/debug.p12` is public, so it proves nothing about who built an APK. See `tools/README.md` for the private key.

## Build

JDK 17 and Android SDK 37.1.

    ./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
    ./gradlew bundleRelease          # the bundle for Google Play
    ./gradlew testDebugUnitTest

Tests against a real sshd, tmux and terminal need Linux; see `tools/README.md`.

## Parts by others

[termlib](https://github.com/connectbot/termlib) (Apache-2.0, with libvterm, MIT), [sshj](https://github.com/hierynomus/sshj)
(Apache-2.0), Bouncy Castle (MIT), [JetBrains Mono](https://www.jetbrains.com/lp/mono/) (OFL 1.1, `licenses/`; a few
symbols were added so that Android does not draw them as emoji).

# VPSBuddy

An Android app for looking after a Linux server from a phone:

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
  Where a folder is asked for, a part of its name is enough: `shop` finds `/srv/web/shop`. A path is completed folder by
  folder, and an icon opens the server's folders to walk through or search.
- **Monitor.** What is wrong comes first: load, memory, disks, failed units, services you chose, and checks of your own.
  A tap on processor, memory, swap or a disk opens the chart of its past; a finger on the chart shows what was
  busiest at that moment. The past is what was read while the monitor was open, kept until the app is closed.
  It recognises the services that probably matter (systemd, OpenRC), says what each is for and offers to watch them.
  Actions open the terminal with the command typed in. You press Enter. For slow performance it shows what work waits
  for (processor, disk, memory), what lies in swap, and MariaDB or MySQL. A saved command that contains
  `systemctl restart <service>` is used instead of the plain one.
  Docker and Podman containers by compose project, with their state, processor and memory, their last lines on request;
  network and disk speed; temperature where the machine has sensors.
- **Files and changes**, from the terminal's menu. The files of the folder the terminal stands in: read, save, share,
  upload, copy a name by a tap, see what each folder takes on the disk. What git has not committed yet and the last commits, down to the coloured lines. A paperclip at the message
  field uploads a picture or a file and types its path, so that a coding agent can look at it.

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

Another tmux of the same user is found too and offered in the list of sessions; it is never joined unasked. Signed in as
root, the app also finds the tmux of other users in `/tmp/tmux-<uid>`. Whoever connects to a tmux does what its server
says, up to running a command. Therefore:

- root joins another user's tmux as that user (`setpriv`, `runuser` or `su`, with an empty environment), never as root;
- an own socket counts in the user's own folder, or when a process of that user names it and the tmux it names holds it
  open; every folder above it belongs to the user or to root;
- names are only names: tmux would run `#(…)` in them; ids are numbers or nothing;
- joining never makes a session and never starts a tmux. When the open one ends, was another user's or does not answer,
  the app asks where to go: nothing typed lands in the next best session.

Programs outside tmux cannot be joined; the app names them, and starts `claude --resume` in a folder of an earlier
conversation. `ElsewhereTest` attacks all of this.

## Files and git

Files go over SFTP on the connection that is open anyway. An upload has a hidden name until it is complete and then
takes a free one; nothing is overwritten, renamed or deleted. What is meant for an agent goes to
`/tmp/sshpal-<user number>`, which only that user can enter. The app never deletes it; most servers clear `/tmp` themselves.

A repository can name programs that git runs when somebody only looks. The app therefore reads every repository through
a private, empty one in the server's memory: it borrows the objects, gets a copy of the index, and none of the
repository's configuration except harmless switches such as `core.autocrlf`. That rules out

- `core.fsmonitor`, hooks, `diff.external`, `diff.*.command`, `textconv`, pagers, aliases, `gpg.program`;
- the filters `clean`, `smudge` and `process`, whatever `.gitattributes` says (Git LFS files show their pointers);
- submodules and nested repositories: git does not enter them, only their commit is compared;
- fetching what a partial clone lacks, and with it `core.sshCommand` and remote helpers;
- locks and changes of the index: only the copy is ever written.

Root never runs git in somebody else's repository: git runs as the owner (`runuser`, `setpriv` or `su`), or not at all.
`GitTest` prepares such a repository and checks that nothing in it ran, and that plain git walks into the same trap.
With `SSHPAL_SUDO=1` it also tries a real root and a real other account.

The folders for suggestions come from one reading per connection with `find`, limited in depth, number and time: the file
systems of `/` and the home folder and other disks (`/proc/mounts`), but no network and no containers; without `.git`, `node_modules`, `vendor` and the insides of hidden folders. They stay in
memory. Only folders used before are kept on the phone. Sizes come from `du`, one folder at a time and only for what is on
the screen; a folder that could not be read whole gets no number. A copied name with a line break or another control
character is copied in quotes, because pasted into a shell it could run something.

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

Until version 1.6.0 the app was called SSHPal, with the application id `cz.netbite.sshpal`. The Kotlin package keeps that
name, and so does everything that already lies on servers and in saved files: the tmux option `@sshpal`, the folder
`/tmp/sshpal-<user number>`, the marks inside a file with servers and in copied checks. A file saved by SSHPal opens here.

## Parts by others

[termlib](https://github.com/connectbot/termlib) (Apache-2.0, with libvterm, MIT), [sshj](https://github.com/hierynomus/sshj)
(Apache-2.0), Bouncy Castle (MIT), [JetBrains Mono](https://www.jetbrains.com/lp/mono/) (OFL 1.1, `licenses/`; a few
symbols were added so that Android does not draw them as emoji).

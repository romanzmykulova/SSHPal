#!/bin/bash
# Runs the app's own setup scripts on a machine that is thrown away afterwards, up to the sign-in prompt of every agent,
# and a second time to prove that repeating does no harm. Makes a user, installs packages: never run it on a machine you keep.
# usage: real-setup.sh <folder with the scripts written by SetupTest> <private key> <output folder>
set -u
scripts=$(cd "$1" && pwd); key=$2; mkdir -p "$3"; out=$(cd "$3" && pwd); bad=0
[ "${CI:-}" = true ] || { echo "Only on a throwaway CI machine."; exit 2; }
say() { echo "::$1 title=Real setup::$(printf '%s' "$2" | sed 's/%/%25/g' | awk '{ printf "%s%%0A", $0 }' | cut -c1-3000)"; }
fail() { bad=1; say error "$1"; }
buddy() { ssh -i "$key" -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -o BatchMode=yes buddy@127.0.0.1 "$@"; }

sudo mkdir -p /run/sshd; sudo ssh-keygen -A >/dev/null; pgrep -x sshd >/dev/null || sudo /usr/sbin/sshd

for round in 1 2; do
  sudo sh "$scripts/admin.sh" > "$out/admin-$round.txt" 2>&1
  [ "$(cat "$scripts/admin.sh.state")" = done ] || fail "admin, round $round: $(tail -n 15 "$out/admin-$round.txt")"
done
[ "$(getent passwd buddy | cut -d: -f5)" = "VPSBuddy agent" ] || fail "buddy has no mark"
[ "$(sudo grep -c . /home/buddy/.ssh/authorized_keys)" = 1 ] || fail "the key is not there exactly once"
sudo -l -U buddy | grep -q 'not allowed' || fail "buddy may use sudo"
[ -e /var/lib/systemd/linger/buddy ] || fail "linger is off"
buddy true || fail "the key does not open buddy"

# All rights and back again; the agents below are installed by the ordinary user.
for round in 1 2; do sudo sh "$scripts/rights-give.sh" > "$out/give-$round.txt" 2>&1 || fail "rights given, round $round: $(cat "$out/give-$round.txt")"; done
[ "$(buddy 'sudo -n id -u')" = 0 ] || fail "buddy may not do everything"
buddy 'test -e .vpsbuddy/all-rights' || fail "nobody told the agent"
sudo sh "$scripts/rights-take.sh" > "$out/take.txt" 2>&1 || fail "rights taken back: $(cat "$out/take.txt")"
buddy 'sudo -n true' 2>/dev/null && fail "buddy may still do everything"
buddy 'test ! -e .vpsbuddy/all-rights' || fail "the agent still thinks it may"

for agent in Claude Codex Antigravity Grok; do
  for round in 1 2; do
    file=.vpsbuddy/$agent.sh; pane=$out/$agent-$round.txt
    buddy "mkdir -p .vpsbuddy; cat > $file; rm -f $file.state" < "$scripts/$agent.sh"
    # A tmux that is still ending takes the new session with it, so it is asked for until it stands and shows a prompt.
    buddy "tmux kill-server 2>/dev/null; for i in 1 2 3 4 5 6 7 8 9 10; do sleep 1; tmux has-session -t main 2>/dev/null || tmux -u new-session -d -s main -x 60 -y 40 || continue
      sleep 1; tmux capture-pane -p -t main | grep -q . && break; done; tmux send-keys -t main 'sh ~/$file' Enter"
    began=$(date +%s); state=
    while [ $(($(date +%s) - began)) -lt 300 ]; do
      state=$(buddy "cat $file.state 2>/dev/null"); case $state in "at SignIn"|stopped*|done) break;; esac; sleep 2
    done
    # The page and the code come a moment after the heading.
    sleep 20
    # Some ask first in which way: the one marked already, only to see the page that comes then.
    if buddy "tmux -u capture-pane -p -t main" | grep -qi 'sign-in method'; then
      say notice "$agent, round $round, asks first: $(buddy "tmux -u capture-pane -p -t main" | sed -n '/^== Signing in/,$p' | grep . | head -n 12)"
      buddy "tmux send-keys -t main Enter"; sleep 15
    fi
    buddy "tmux -u capture-pane -p -J -S -3000 -t main" > "$pane"
    state=$(buddy "cat $file.state")
    if [ "$state" = "at SignIn" ]; then say notice "$agent, round $round, $(($(date +%s) - began)) s: $(sed -n '/^== Signing in/,$p' "$pane" | grep . | head -n 25)"
    else fail "$agent, round $round: $state. $(grep . "$pane" | tail -n 20)"; fi
    [ $round = 1 ] || grep -q "It is here already" "$pane" || fail "$agent was installed twice"
  done
done
for f in .claude/rules/vpsbuddy.md .codex/AGENTS.md .gemini/AGENTS.md .grok/rules/vpsbuddy.md; do
  buddy "grep -q for-admin $f" || fail "no note in $f"
done
# Of the four only Grok tells without an account which rules it found; asked in a repository below the home folder.
say notice "Grok's rules in ~/shop: $(buddy 'mkdir -p shop; cd shop; git init -q .; timeout 60 ~/.local/bin/grok inspect 2>&1 | grep -i -A3 rule | head -n 20')"
buddy "tmux kill-server" 2>/dev/null
exit $bad

#!/bin/bash
# A throwaway SSH server for tests: own port, keys, home folder and tmux socket, nothing of the real account.
# usage: lab-sshd.sh start|down|cut|freeze|stop <folder> [port]
set -eu
cmd=$1; mkdir -p "$2"; dir=$(cd "$2" && pwd); port=${3:-2299}
tmux_dir=$dir/tmux
below() { for p in $(pgrep -P "$1"); do echo "$p"; below "$p"; done; }
sessions() { [ -f "$dir/sshd.pid" ] && below "$(cat "$dir/sshd.pid")"; cat "$dir/frozen" 2>/dev/null || true; }
stop() {
  kill -9 $(sessions) 2>/dev/null || true; rm -f "$dir/frozen"
  [ -f "$dir/sshd.pid" ] && { kill "$(cat "$dir/sshd.pid")" 2>/dev/null || true; rm -f "$dir/sshd.pid"; }
  return 0
}
start() {
  mkdir -p "$dir/home" "$tmux_dir"
  # The app trusts no socket below a folder that others can write to, and a umask of 002 would make this one such.
  chmod 700 "$dir" "$tmux_dir"
  for t in ed25519 rsa; do [ -f "$dir/host_$t" ] || ssh-keygen -q -t $t -N '' -C lab -f "$dir/host_$t"; done
  [ -f "$dir/client" ] || ssh-keygen -q -t ed25519 -N '' -C lab-client -f "$dir/client"
  chmod 600 "$dir"/host_* "$dir/client"
  touch "$dir/authorized"; grep -qFf "$dir/client.pub" "$dir/authorized" || cat "$dir/client.pub" >> "$dir/authorized"
  printf "PS1='demo@server:\\\\w\\\\$ '\nHISTFILE=\n" > "$dir/home/.bashrc"; echo '. ~/.bashrc' > "$dir/home/.bash_profile"
  cat > "$dir/sshd_config" <<C
Port $port
ListenAddress ${LISTEN:-127.0.0.1}
HostKey $dir/host_ed25519
HostKey $dir/host_rsa
AuthorizedKeysFile $dir/authorized
PidFile $dir/sshd.pid
StrictModes no
UsePAM no
PasswordAuthentication no
KbdInteractiveAuthentication no
Subsystem sftp internal-sftp
SetEnv HOME=$dir/home TMUX_TMPDIR=$tmux_dir SHELL=/bin/bash
C
  /usr/sbin/sshd -f "$dir/sshd_config" -E "$dir/sshd.log"
  for _ in 1 2 3 4 5 6 7 8 9 10; do [ -s "$dir/sshd.pid" ] && break; sleep 0.2; done
}
case $cmd in
  start) stop; start ;;
  # Live connections fall silent without closing, as when a phone changes networks; new ones work.
  freeze) sessions > "$dir/frozen.new"; mv "$dir/frozen.new" "$dir/frozen"; kill -STOP $(cat "$dir/frozen") ;;
  # Connections break off as when a phone loses its network; what ran in them learns it from the closed terminal.
  cut) for p in $(below "$(cat "$dir/sshd.pid")"); do case $(ps -o comm= -p "$p") in sshd*) kill -9 "$p" ;; esac; done ;;
  # Every connection dies and nobody listens; tmux goes on.
  down) stop ;;
  stop) stop; TMUX_TMPDIR=$tmux_dir tmux kill-server 2>/dev/null || true ;;
esac

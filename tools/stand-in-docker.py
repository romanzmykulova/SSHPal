#!/usr/bin/env python3
"""Answers like `docker` for tests where none may run. Put it on the PATH of the lab server under that name.

The containers are written in the shapes of `docker ps`, `inspect` and `stats`; a field that Docker does not have fails
as it does there. STAND_IN=denied|down|empty in the file `stand-in` beside it changes the answer. It never starts anything.
"""
import datetime, json, os, re, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
try: MODE = open(f"{HERE}/stand-in").read().strip()
except OSError: MODE = ""
NOW = datetime.datetime.now(datetime.timezone.utc)
ZERO = "0001-01-01T00:00:00Z"


def ago(seconds): return (NOW - datetime.timedelta(seconds=seconds)).strftime("%Y-%m-%dT%H:%M:%S.123456789Z")


def make(n, name, image, status, state, cpu="", mem="", project=None, ports="", **more):
    began, ended = more.get("began", 0), more.get("ended", 0)
    return {
        "ps": {"ID": (f"{n:02x}" * 32), "Names": name, "Image": image, "Status": status, "Ports": ports},
        "inspect": {
            "Id": (f"{n:02x}" * 32), "Name": "/" + name, "RestartCount": more.get("restarts", 0),
            "State": {"Status": state, "StartedAt": ago(began) if began else ZERO, "FinishedAt": ago(ended) if ended else ZERO,
                      "ExitCode": more.get("code", 0), "OOMKilled": more.get("oom", False)},
            "Config": {"Image": image, "Labels": {"com.docker.compose.project": project} if project else {}},
        },
        "stats": {"ID": (f"{n:02x}" * 6), "CPUPerc": cpu, "MemUsage": mem} if state == "running" else None,
    }


ALL = [
    make(1, "shop-web-1", "nginx:1.29-alpine", "Up 3 days (healthy)", "running", "4.21%", "18.4MiB / 31.2GiB", "shop", "0.0.0.0:8080->80/tcp, [::]:8080->80/tcp", began=3 * 86400),
    make(2, "shop-db-1", "postgres:18", "Up 3 days (healthy)", "running", "162.50%", "1.352GiB / 2GiB", "shop", "5432/tcp", began=3 * 86400),
    make(3, "shop-worker-1", "registry.example.com/shop/worker:2026.12", "Restarting (1) 4 seconds ago", "restarting", project="shop", began=5, ended=4, code=1, restarts=14),
    make(4, "photos", "ghcr.io/example/photos:latest", "Up 2 hours (unhealthy)", "running", "0.38%", "612.7MiB / 31.2GiB", ports="0.0.0.0:2283->2283/tcp", began=7200),
    make(5, "nightly-backup", "restic/restic:0.18.1", "Exited (0) 9 hours ago", "exited", began=9 * 3600 + 120, ended=9 * 3600),
    make(6, "importer", "python:3.14-slim", "Exited (137) 2 days ago", "exited", began=3 * 86400, ended=2 * 86400, code=137, oom=True),
]


def render(template, values):
    def one(m):
        what = m.group(1)
        label = re.fullmatch(r'json \(index \.Config\.Labels "([^"]+)"\)', what)
        if label: return json.dumps((values["Config"]["Labels"] or {}).get(label.group(1), ""))
        if not what.startswith("json ."): sys.exit(f"template parsing error: {what}")
        v = values
        for part in what[6:].split("."):
            if part not in v: sys.exit(f"template: :1: can't evaluate field {part}")
            v = v[part]
        return json.dumps(v)
    return re.sub(r"\{\{(.*?)\}\}", one, template)


args = sys.argv[1:]
if MODE == "denied": sys.exit("permission denied while trying to connect to the Docker daemon socket at unix:///var/run/docker.sock: Get \"http://%2Fvar%2Frun%2Fdocker.sock/v1.47/containers/json?all=1\": dial unix /var/run/docker.sock: connect: permission denied")
if MODE == "down": sys.exit("Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?")
rows = [] if MODE == "empty" else ALL
form = args[args.index("--format") + 1] if "--format" in args else ""
if args[0] == "ps":
    for c in rows: print(render(form, c["ps"]))
elif args[0] == "inspect":
    for c in rows:
        if c["inspect"]["Id"] in args: print(render(form, c["inspect"]))
elif args[0] == "stats":
    open(f"{HERE}/stats-asked", "a").write("x"); time.sleep(2)
    for c in rows:
        if c["stats"]: print(render(form, c["stats"]))
elif args[0] == "logs":
    for i in range(1, 60)[-int(args[args.index("--tail") + 1]):]: print(f"\x1b[32mINFO\x1b[0m  request {i} answered in {i * 7 % 40} ms", flush=True)
    print("\x1b[31mERROR\x1b[0m could not reach the mail server", file=sys.stderr)
else: sys.exit(f"docker: '{args[0]}' is not a docker command here")

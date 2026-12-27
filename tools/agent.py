#!/usr/bin/env python3
"""Command line for the Agent script's socket.

The Agent script (scripts/APOS/Agent.java) turns a running client into
something you can drive one line at a time. This is the other end of that
socket, and it exists so you do not have to remember the wire format:

    tools/agent.py state
    tools/agent.py scene 15
    tools/agent.py walkTo 330 557
    tools/agent.py attackNpc 3

Any public method on Script is a valid command -- the client dispatches by
name, so this tool needs no table of verbs and never goes out of date.

Pass several commands separated by -- to run them over one connection, which
matters when you are stepping something through quickly:

    tools/agent.py walkTo 330 557 -- state

--watch repeats a command until it prints something new, for waiting on a
walk or a fight to finish without a sleep-and-hope loop. Better still is the
client's own `until`, which tests on the script thread every tick:

    tools/agent.py until 30000 getInventoryCount ">=" 27

Two commands are run here rather than in the client:

    tools/agent.py goto 285 572     plan the route with the server's own
                                    collision map (rscd-server/tools/route.py),
                                    hand it to walkPath, and wait for the walk
                                    to arrive or report where it stuck
    tools/agent.py events --follow  print everything the server says, as it
                                    says it, until interrupted
"""

import argparse
import json
import os
import socket
import sys
import time

DEFAULT_PORT = 43800


class Agent(object):
    # Comfortably longer than the client's own 15s ceiling on a call, so a
    # slow tick is reported by the client as a timeout rather than by this.
    def __init__(self, host="127.0.0.1", port=DEFAULT_PORT, timeout=40.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.rf = self.sock.makefile("r")
        self.n = 0

    def call(self, method, *args):
        self.n += 1
        parts = [str(self.n), method]
        for a in args:
            a = str(a)
            parts.append('"%s"' % a if " " in a else a)
        self.sock.sendall((" ".join(parts) + "\n").encode())
        line = self.rf.readline()
        if not line:
            raise IOError("client closed the connection")
        return json.loads(line)

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


def show(reply, raw):
    if raw:
        print(json.dumps(reply))
    elif reply.get("ok"):
        print(json.dumps(reply.get("result")))
    else:
        print("error: %s" % reply.get("error"), file=sys.stderr)
    return bool(reply.get("ok"))


SERVER_ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "rscd-server")


def plan(sx, sy, gx, gy, step):
    """Waypoints from the server's collision map, every `step` tiles."""
    sys.path.insert(0, os.path.join(SERVER_ROOT, "tools"))
    import route as r
    grid = r.Map(SERVER_ROOT)
    path = r.route(grid, (sx, sy), (gx, gy))
    if path is None:
        raise RuntimeError("no route from %d,%d to %d,%d -- a gate or door is in the way, "
                           "and the client has to click it" % (sx, sy, gx, gy))
    return r.sample(path, step)


def goto(a, gx, gy, step, timeout):
    st = a.call("state")["result"]
    pts = plan(st["x"], st["y"], gx, gy, step)
    flat = []
    for x, y in pts:
        flat += [x, y]
    show(a.call("walkPath", *flat), False)
    # A walk is a long way from one tick, so wait for it in slices rather than
    # one until that outlives the socket's patience.
    deadline = time.time() + timeout
    while time.time() < deadline:
        r = a.call("until", 15000, "jobActive", "==", "false")
        if r.get("ok") and r["result"]["met"]:
            last = a.call("job")["result"]["last"]
            print(last)
            return last.startswith("arrived")
    print("still walking after %ds" % timeout, file=sys.stderr)
    return False


def follow(a, after):
    while True:
        r = a.call("events", after)["result"]
        for e in r["events"]:
            seq, ms, kind, who, text = e[0], e[1], e[2], e[3], e[4]
            stamp = time.strftime("%H:%M:%S", time.localtime(ms / 1000.0))
            print("%s %-6s %s%s" % (stamp, kind, (who + ": ") if who else "", text), flush=True)
        after = r["seq"]
        time.sleep(0.5)


def main():
    p = argparse.ArgumentParser(add_help=True)
    p.add_argument("--port", type=int, default=DEFAULT_PORT)
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--raw", action="store_true", help="print the whole reply envelope")
    p.add_argument("--watch", type=float, metavar="SECS",
                   help="repeat until the result changes or SECS elapse")
    p.add_argument("command", nargs=argparse.REMAINDER)
    opt = p.parse_args()

    if not opt.command:
        p.error("give a command, e.g. state")

    # Split on -- into separate calls sharing one connection.
    batches, cur = [], []
    for tok in opt.command:
        if tok == "--":
            if cur:
                batches.append(cur)
            cur = []
        else:
            cur.append(tok)
    if cur:
        batches.append(cur)

    try:
        a = Agent(opt.host, opt.port)
    except OSError as e:
        print("cannot reach the agent on %s:%d (%s) -- is the client running "
              "with the Agent script loaded?" % (opt.host, opt.port, e), file=sys.stderr)
        return 2

    ok = True
    try:
        first = batches[0]
        if first[0] == "goto":
            step = 4
            rest = [t for t in first[1:] if not t.startswith("--step=")]
            for t in first[1:]:
                if t.startswith("--step="):
                    step = int(t.split("=", 1)[1])
            return 0 if goto(a, int(rest[0]), int(rest[1]), step, 900) else 1
        if first[0] == "events" and "--follow" in first:
            nums = [t for t in first[1:] if t != "--follow"]
            try:
                follow(a, int(nums[0]) if nums else a.call("events", 0, 0)["result"]["seq"])
            except KeyboardInterrupt:
                pass
            return 0
        if opt.watch is not None:
            first = a.call(*batches[0])
            baseline = json.dumps(first.get("result"))
            deadline = time.time() + opt.watch
            while time.time() < deadline:
                time.sleep(0.4)
                reply = a.call(*batches[0])
                if json.dumps(reply.get("result")) != baseline:
                    return 0 if show(reply, opt.raw) else 1
            ok = show(first, opt.raw)
        else:
            for b in batches:
                ok = show(a.call(*b), opt.raw) and ok
    finally:
        a.close()
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())

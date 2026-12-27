import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.util.*;

/**
 * A remote-control socket for the scripting API.
 *
 * Every other script in this folder decides for itself what to do. This one
 * decides nothing: it opens a loopback socket, takes one command per line,
 * calls the matching Script method, and hands back the answer as JSON. The
 * decisions happen wherever the other end of that socket lives -- a shell, a
 * program, a person typing into netcat.
 *
 * Why bother, when a script can already do all of this in Java? Because a
 * script has to be written, compiled and restarted for every change of mind.
 * Driving the same API from outside means you can look at the world, decide,
 * act, and look again, without the client ever restarting.
 *
 * Protocol, deliberately boring:
 *
 *   in    <id> <method> [arg ...]     args split on spaces, "quoted" allowed
 *   out   {"id":1,"ok":true,"result":...}
 *
 * Any public method on Script (and the Methods layer under it) is callable by
 * name -- this dispatches by reflection rather than listing them, so the
 * socket gains new verbs the moment the API does. `help` lists them. On top
 * of that sit the things a script gets for free by being a loop in the
 * client, and a remote driver does not:
 *
 *   ping                      proof the script is still alive
 *   state                     position, health, fatigue, levels, inventory
 *   scene [radius] [names]    npcs, objects, walls, ground items, players
 *   inv | bank | shop | trade | menu
 *                             the open interfaces, itemised, with names
 *   events [after] [max]      what the server said: messages, chat, pms,
 *                             trade requests, each with a sequence number
 *   waitEvent <ms> <text...>  block until a line containing text arrives
 *   until <ms> <method> [args] <op> <value>
 *                             block until a getter satisfies the test,
 *                             evaluated on the script thread every tick
 *   do <cmd> ; <cmd> ; ...    several commands in the same tick
 *   walkPath x y x y ...      walk a waypoint list in the background
 *   job | jobActive | cancel  that walk's progress, or stop it
 *   answerMatch <text>        pick the menu option containing text
 *   talkById | attackById | castById | pickupById | objectById
 *                             find and act in one tick (see byId)
 *   runScript Name(args)      hand the client over to an ordinary script
 *   help [prefix]             every callable verb and its parameters
 *
 * Threading is the one subtle part. The client is not thread-safe and every
 * API call has to land on the script's own thread, so a socket thread only
 * ever parks a request in a queue; main() runs it on the next tick and wakes
 * the waiter. Nothing touches the client from a socket thread. Nothing. The
 * event log is the one exception, and it is ours, not the client's.
 */
public class Agent extends Script {

    private static final int DEFAULT_PORT = 43800;
    private static final int DEFAULT_RADIUS = 20;
    private static final int EVENT_CAPACITY = 2000;

    /* A request parked by a socket thread, executed by the script thread. */
    private static final class Call {
        String id, method;
        String[] args;
        String reply;       /* set by the script thread when done */
        boolean done;
        long deadline;      /* for until: when to give up */
        long started;
    }

    private final LinkedList<Call> queue = new LinkedList<Call>();
    /* Untils that have been looked at and are not yet true. */
    private final LinkedList<Call> waiting = new LinkedList<Call>();
    private ServerSocket listener;
    private int port = DEFAULT_PORT;

    /*
     * The listener the previous instance left behind. A relogin restarts
     * the script, and the restart is a new Agent whose predecessor's accept
     * thread still owns the port -- so the new one failed to bind, served
     * nothing, and from outside the bot looked dead until its process was
     * killed. Closing the old listener first hands the port over; the old
     * accept loop sees the close and leaves.
     */
    private static ServerSocket previous;

    /*
     * The event log outlives any one Agent for the same reason: a relogin or
     * a runScript is a new Agent, and a driver that asks "what happened while
     * I was away" across one should not be told "nothing" because the
     * instance that heard it is gone.
     *
     * A static field is not enough. Every load compiles the script afresh into
     * a new class loader, so each Agent has its own copy of every static, and
     * the log restarted at 1 on the first runScript Agent it was tested with.
     * The JVM's system properties are the one table every loader shares, and
     * a LinkedList and a long[] are bootstrap classes, so all loaders agree on
     * what they are. The listener rides along the same way.
     */
    private static final LinkedList<String> events = shared("Agent.events", new LinkedList<String>());
    private static final long[] seq = shared("Agent.seq", new long[1]);

    @SuppressWarnings("unchecked")
    private static <T> T shared(String key, T fresh) {
        Properties p = System.getProperties();
        synchronized (p) {
            Object o = p.get(key);
            if (o != null && o.getClass() == fresh.getClass()) { return (T) o; }
            p.put(key, fresh);
            return fresh;
        }
    }

    private static ServerSocket previousListener() {
        Object o = System.getProperties().get("Agent.listener");
        return o instanceof ServerSocket ? (ServerSocket) o : previous;
    }

    public Agent(Extension e) {
        super(e);
    }

    public void init(String params) {
        if (params != null && params.trim().length() > 0) {
            try { port = Integer.parseInt(params.trim()); } catch (Exception ignored) { }
        }
        /*
         * Bind, closing whoever holds the port first, and try again if a
         * sibling got in between. The sibling is real: ScriptRunner marks a
         * session active a moment before the new script's thread exists, and
         * a resume check landing in that gap launches the script a second
         * time. The later launch stops the earlier one, so the last Agent to
         * get here is the one that lives -- and it has to win the port, or the
         * bot runs a script with no socket and looks dead from outside.
         */
        IOException last = null;
        for (int attempt = 0; attempt < 10 && listener == null; attempt++) {
            ServerSocket old = previousListener();
            if (old != null) {
                try { old.close(); } catch (IOException ignored) { }
                previous = null;
            }
            try {
                /* Loopback only. This is a remote control for the machine's
                 * owner, not a service, and it must never be reachable from
                 * off-box. */
                listener = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
                previous = listener;
                System.getProperties().put("Agent.listener", listener);
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(300); } catch (InterruptedException stop) { return; }
            }
        }
        if (listener == null) {
            System.out.println("Agent: could not listen on " + port + ": " + last);
            return;
        }
        System.out.println("Agent: listening on 127.0.0.1:" + port);
        record("agent", "", "listening on " + port);
        Thread t = new Thread(new Runnable() {
            public void run() { accept(); }
        }, "agent-accept");
        t.setDaemon(true);
        t.start();
    }

    /* ---------------- what the server says ---------------- */

    /*
     * Everything the server says goes to stdout and into the event log.
     *
     * The socket can describe where things are but not what was said, and a
     * dialogue is nothing but what was said -- so driving a conversation from
     * outside meant guessing whether a line had landed. The log is the
     * transcript: `events` reads it, `waitEvent` blocks on it. NPC chat comes
     * through the public-chat hook rather than the server one, so both are in.
     */
    public void onServerMessage(String message) {
        System.out.println("Agent< " + message);
        record("server", "", message);
    }

    public void onChatMessage(String message, String player, boolean moderator, boolean administrator) {
        System.out.println("Agent< " + player + ": " + message);
        record("chat", player, message);
    }

    public void onPrivateMessage(String message, String player, boolean moderator, boolean administrator) {
        System.out.println("Agent< (pm) " + player + ": " + message);
        record("pm", player, message);
    }

    public void onTradeRequest(String player) {
        System.out.println("Agent< (trade) " + player);
        record("trade", player, "wishes to trade with you");
    }

    /* Colour codes (@que@, @gry@...) are the client's paint instructions,
       not words; a driver searching for "You manage to obtain" should not
       have to know which colour it arrives in. Kept raw as well, since the
       colour is sometimes the information (@pnk@ marks a player attacker). */
    private static String plain(String s) {
        return s == null ? "" : s.replaceAll("@[a-z0-9]{3}@", "").replaceAll("~[0-9]{3}~", "").trim();
    }

    private static void record(String kind, String from, String text) {
        synchronized (events) {
            seq[0]++;
            events.addLast("[" + seq[0] + "," + System.currentTimeMillis() + "," + str(kind) + ","
                + str(from) + "," + str(plain(text)) + "," + str(text) + "]");
            while (events.size() > EVENT_CAPACITY) { events.removeFirst(); }
            events.notifyAll();
        }
    }

    private static long seqOf(String e) {
        return Long.parseLong(e.substring(1, e.indexOf(',')));
    }

    /**
     *   events [after] [max]
     * Entries [seq, millis, kind, from, plain text, raw text] with seq greater
     * than `after`, oldest first. The reply carries the latest seq, so the
     * next call passes it back and sees only what is new.
     */
    private static String eventsSince(long after, int max) {
        StringBuilder b = new StringBuilder("{\"seq\":");
        synchronized (events) {
            b.append(seq[0]).append(",\"events\":[");
            ArrayList<String> out = new ArrayList<String>();
            for (Iterator<String> it = events.descendingIterator(); it.hasNext() && out.size() < max; ) {
                String e = it.next();
                if (seqOf(e) <= after) { break; }
                out.add(e);
            }
            for (int i = out.size() - 1, w = 0; i >= 0; i--) {
                if (w++ > 0) { b.append(','); }
                b.append(out.get(i));
            }
        }
        return b.append("]}").toString();
    }

    /**
     *   waitEvent <ms> <text...>
     * Block until a line arriving after the call contains the text (case
     * insensitive, colour codes ignored), or the time runs out. Several
     * alternatives can be given separated by |, so "obtain|scratch|no ore"
     * waits for whichever answer the rock gives.
     */
    private static String waitEvent(String[] args) {
        long ms = Long.parseLong(args[0]);
        StringBuilder t = new StringBuilder();
        for (int i = 1; i < args.length; i++) { if (i > 1) { t.append(' '); } t.append(args[i]); }
        String[] wants = t.toString().toLowerCase().split("\\|");
        long deadline = System.currentTimeMillis() + ms;
        long from;
        synchronized (events) {
            from = seq[0];
            while (true) {
                for (Iterator<String> it = events.descendingIterator(); it.hasNext(); ) {
                    String e = it.next();
                    if (seqOf(e) <= from) { break; }
                    String low = e.toLowerCase();
                    for (String w : wants) {
                        if (w.trim().length() > 0 && low.contains(w.trim())) {
                            return "{\"met\":true,\"event\":" + e + "}";
                        }
                    }
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) { return "{\"met\":false,\"seq\":" + seq[0] + "}"; }
                try { events.wait(Math.min(left, 500)); } catch (InterruptedException e) { return "{\"met\":false}"; }
            }
        }
    }

    /* ---------------- socket side ---------------- */

    private void accept() {
        while (true) {
            final Socket s;
            try {
                s = listener.accept();
            } catch (IOException e) {
                /* A closed listener is a successor taking the port: stop. */
                if (listener.isClosed()) { return; }
                continue;
            }
            /* One thread per connection, so a driver blocked in waitEvent or
               until does not lock out a second one asking for the scene. */
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try { serve(s); } catch (IOException ignored) {
                    } finally { try { s.close(); } catch (IOException ignored) { } }
                }
            }, "agent-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(Socket s) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream()));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (line.length() == 0) { continue; }
            String reply;
            try {
                reply = submit(line);
            } catch (Throwable t) {
                reply = err("0", t.toString());
            }
            out.write(reply);
            out.write("\n");
            out.flush();
        }
    }

    /* Park a request and block this (socket) thread until main() runs it. */
    private String submit(String line) {
        String[] tok = tokenize(line);
        Call c = new Call();
        c.id = tok.length > 0 ? tok[0] : "0";
        c.method = tok.length > 1 ? tok[1] : "";
        c.args = new String[Math.max(0, tok.length - 2)];
        for (int i = 0; i < c.args.length; i++) { c.args[i] = tok[i + 2]; }

        /* These never touch the client, so they are answered right here and
           cannot be held up behind a slow tick. */
        try {
            if (c.method.equals("ping")) { return ok(c.id, "\"pong\""); }
            if (c.method.equals("events")) {
                long after = c.args.length > 0 ? Long.parseLong(c.args[0]) : 0L;
                int max = c.args.length > 1 ? Integer.parseInt(c.args[1]) : 200;
                return ok(c.id, eventsSince(after, max));
            }
            if (c.method.equals("waitEvent")) { return ok(c.id, waitEvent(c.args)); }
            if (c.method.equals("help")) { return ok(c.id, help(c.args.length > 0 ? c.args[0] : "")); }
        } catch (Throwable t) {
            return err(c.id, t.toString());
        }

        long wait = 15000;
        if (c.method.equals("until")) {
            long ms = Long.parseLong(c.args[0]);
            c.deadline = System.currentTimeMillis() + ms;
            wait = ms + 5000;
        }
        c.started = System.currentTimeMillis();
        synchronized (queue) { queue.addLast(c); }
        synchronized (c) {
            long deadline = System.currentTimeMillis() + wait;
            while (!c.done && System.currentTimeMillis() < deadline) {
                try { c.wait(200); } catch (InterruptedException ignored) { }
            }
        }
        if (!c.done) {
            synchronized (queue) { queue.remove(c); }
            return "{\"id\":" + num(c.id) + ",\"ok\":false,\"error\":\"timeout\"}";
        }
        return c.reply;
    }

    /* Split on whitespace, honouring "double quoted" runs so chat and player
     * names survive the trip. */
    private static String[] tokenize(String line) {
        ArrayList<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false, any = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') { quoted = !quoted; any = true; continue; }
            if (!quoted && (ch == ' ' || ch == '\t')) {
                if (any) { out.add(cur.toString()); cur.setLength(0); any = false; }
                continue;
            }
            cur.append(ch);
            any = true;
        }
        if (any) { out.add(cur.toString()); }
        return out.toArray(new String[out.size()]);
    }

    /* ---------------- script side ---------------- */

    public int main() {
        /* The background walk advances whether or not anyone is asking. */
        tickJob();

        /* Untils parked on earlier ticks get looked at again every tick.
           Their test reads the client, so it happens here and only here. */
        if (!waiting.isEmpty()) {
            for (Iterator<Call> it = waiting.iterator(); it.hasNext(); ) {
                Call w = it.next();
                if (checkUntil(w)) { it.remove(); }
            }
        }

        Call c;
        synchronized (queue) { c = queue.isEmpty() ? null : queue.removeFirst(); }
        if (c == null) { return waiting.isEmpty() && job == null ? 50 : 30; }
        if (c.method.equals("until")) {
            if (!checkUntil(c)) { waiting.add(c); }
            return 20;
        }
        finish(c, execute(c.id, c.method, c.args));
        return 20;
    }

    private void finish(Call c, String reply) {
        synchronized (c) { c.reply = reply; c.done = true; c.notifyAll(); }
    }

    private String execute(String id, String method, String[] args) {
        try {
            return ok(id, run(method, args));
        } catch (InvocationTargetException e) {
            return err(id, e.getCause() == null ? e.toString() : e.getCause().toString());
        } catch (Throwable t) {
            return err(id, t.toString());
        }
    }

    private static String ok(String id, String result) {
        return "{\"id\":" + num(id) + ",\"ok\":true,\"result\":" + result + "}";
    }

    private static String err(String id, String msg) {
        return "{\"id\":" + num(id) + ",\"ok\":false,\"error\":" + str(msg) + "}";
    }

    private String run(String method, String[] args) throws Exception {
        if (method.equals("state"))  { return state(); }
        if (method.equals("scene")) {
            int r = DEFAULT_RADIUS;
            boolean names = false;
            for (String a : args) {
                if (a.equals("names")) { names = true; } else { r = Integer.parseInt(a); }
            }
            return scene(r, names);
        }
        if (method.equals("inv"))    { return inv(); }
        if (method.equals("bank"))   { return bank(); }
        if (method.equals("shop"))   { return shop(); }
        if (method.equals("trade"))  { return trade(); }
        if (method.equals("menu"))   { return menu(); }
        if (method.equals("do"))     { return doMany(args); }
        if (method.equals("walkPath")) { return walkPath(args); }
        if (method.equals("job"))    { return jobStatus(); }
        /* A plain boolean for until: until 15000 jobActive == false */
        if (method.equals("jobActive")) { return String.valueOf(job != null); }
        if (method.equals("cancel")) { String s = jobStatus(); job = null; return s; }
        if (method.equals("answerMatch")) { return answerMatch(args); }
        if (method.equals("runScript")) { return runScript(args); }
        if (method.equals("talkById") || method.equals("attackById")) { return byId(method, args); }
        if (method.equals("castById"))   { return castById(args); }
        if (method.equals("pickupById")) { return pickupById(args); }
        if (method.equals("objectById")) { return objectById(args); }
        return json(invoke(method, args));
    }

    /*
     *   do <cmd> ; <cmd> ; ...
     * Several commands in one tick, results in order. For the things that go
     * wrong across a tick boundary: an index fetched by one request and used
     * by the next, or a menu that a second request finds already answered.
     */
    private String doMany(String[] args) {
        StringBuilder b = new StringBuilder("[");
        ArrayList<String> cur = new ArrayList<String>();
        int w = 0;
        for (int i = 0; i <= args.length; i++) {
            if (i == args.length || args[i].equals(";")) {
                if (!cur.isEmpty()) {
                    String m = cur.remove(0);
                    if (w++ > 0) { b.append(','); }
                    b.append(execute(String.valueOf(w), m, cur.toArray(new String[cur.size()])));
                    cur.clear();
                }
            } else {
                cur.add(args[i]);
            }
        }
        return b.append(']').toString();
    }

    /* ---------------- until ---------------- */

    /*
     *   until <ms> <method> [args] <op> <value>
     * op is one of == != < > <= >= ~ (contains, for strings and arrays).
     * The getter runs on the script thread every tick, so this is the client's
     * own view at tick resolution -- not a remote poll with a round trip and a
     * guess at the sleep between. Replies {"met":bool,"value":...,"ms":n}.
     */
    private boolean checkUntil(Call c) {
        try {
            int n = c.args.length;
            if (n < 4) { finish(c, err(c.id, "until <ms> <method> [args] <op> <value>")); return true; }
            String op = c.args[n - 2], want = c.args[n - 1];
            String[] margs = Arrays.copyOfRange(c.args, 2, n - 2);
            String got = run(c.args[1], margs);
            boolean met = test(got, op, want);
            long ms = System.currentTimeMillis() - c.started;
            if (met || System.currentTimeMillis() >= c.deadline) {
                finish(c, ok(c.id, "{\"met\":" + met + ",\"value\":" + got + ",\"ms\":" + ms + "}"));
                return true;
            }
            return false;
        } catch (Throwable t) {
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            finish(c, err(c.id, cause.toString()));
            return true;
        }
    }

    private static boolean test(String got, String op, String want) {
        String g = got.startsWith("\"") && got.endsWith("\"") && got.length() >= 2 ? got.substring(1, got.length() - 1) : got;
        if (op.equals("~"))  { return g.toLowerCase().contains(want.toLowerCase()); }
        if (op.equals("!~")) { return !g.toLowerCase().contains(want.toLowerCase()); }
        if (op.equals("==")) { return g.equals(want) || numEq(g, want); }
        if (op.equals("!=")) { return !(g.equals(want) || numEq(g, want)); }
        double a, b;
        try { a = Double.parseDouble(g); b = Double.parseDouble(want); } catch (NumberFormatException e) { return false; }
        if (op.equals("<"))  { return a < b; }
        if (op.equals(">"))  { return a > b; }
        if (op.equals("<=")) { return a <= b; }
        if (op.equals(">=")) { return a >= b; }
        throw new IllegalArgumentException("unknown op " + op);
    }

    private static boolean numEq(String a, String b) {
        try { return Double.parseDouble(a) == Double.parseDouble(b); } catch (NumberFormatException e) { return false; }
    }

    /* ---------------- the background walk ---------------- */

    /*
     * A walk too long for one walkTo -- the client only paths within its
     * loaded sectors -- given as waypoints, five or so tiles apart, the way
     * tools/route.py samples them. The job steps it from main() so the
     * driver is free to watch, chat or answer a trade meanwhile.
     *
     * It never improvises. A waypoint it cannot reach in 20 seconds stops the
     * job with "stuck" and the walls and objects next to it, because the
     * answer is nearly always a shut door and the driver can see which one;
     * walking blind round it is how bots end up somewhere stranger.
     */
    private int[][] job;
    private int jobAt;
    private long jobMoved, jobSent;
    private int jobLastX, jobLastY;
    private String jobEnd = "none";

    private String walkPath(String[] args) {
        if (args.length < 2 || args.length % 2 != 0) {
            throw new IllegalArgumentException("walkPath x y [x y ...]");
        }
        int[][] path = new int[args.length / 2][2];
        for (int i = 0; i < path.length; i++) {
            path[i][0] = Integer.parseInt(args[i * 2]);
            path[i][1] = Integer.parseInt(args[i * 2 + 1]);
        }
        /* Start at the nearest waypoint, not the first: a driver that hands
           over the whole route from wherever the bot happens to be should not
           be walked back to the beginning of it. Ties go forward. */
        int best = 0, bestD = Integer.MAX_VALUE;
        for (int i = 0; i < path.length; i++) {
            int d = distanceTo(path[i][0], path[i][1]);
            if (d <= bestD) { best = i; bestD = d; }
        }
        job = path;
        jobAt = best;
        jobMoved = System.currentTimeMillis();
        jobSent = 0;
        jobLastX = getX();
        jobLastY = getY();
        jobEnd = "walking";
        return jobStatus();
    }

    private void tickJob() {
        if (job == null) { return; }
        long now = System.currentTimeMillis();
        if (getX() != jobLastX || getY() != jobLastY) {
            jobLastX = getX();
            jobLastY = getY();
            jobMoved = now;
        }
        int[] wp = job[jobAt];
        int d = distanceTo(wp[0], wp[1]);
        boolean last = jobAt == job.length - 1;
        if (d <= (last ? 0 : 2)) {
            if (last) {
                jobEnd = "arrived " + getX() + "," + getY();
                record("job", "", jobEnd);
                job = null;
                return;
            }
            jobAt++;
            wp = job[jobAt];
            jobSent = 0;
        }
        if (now - jobMoved > 20000) {
            jobEnd = "stuck at " + getX() + "," + getY() + " short of " + wp[0] + "," + wp[1]
                + " near " + nearbyBlockers();
            record("job", "", jobEnd);
            job = null;
            return;
        }
        if (inCombat()) { return; }
        /* Re-send when the last order ran out, or every 3s regardless: a walk
           the client refused because a sector was still loading is otherwise
           a bot waiting for a walk that was never sent. */
        if (!isWalking() || now - jobSent > 3000) {
            walkTo(wp[0], wp[1]);
            jobSent = now;
        }
    }

    private String nearbyBlockers() {
        StringBuilder b = new StringBuilder();
        int n = getWallObjectCount();
        for (int i = 0; i < n; i++) {
            if (distanceTo(getWallObjectX(i), getWallObjectY(i)) <= 2) {
                b.append("wall ").append(getWallObjectId(i)).append(' ').append(WallObjectName(getWallObjectId(i)))
                 .append('@').append(getWallObjectX(i)).append(',').append(getWallObjectY(i)).append("; ");
            }
        }
        n = getObjectCount();
        for (int i = 0; i < n; i++) {
            if (distanceTo(getObjectX(i), getObjectY(i)) <= 2) {
                b.append("obj ").append(getObjectId(i)).append(' ').append(getObjectName(getObjectId(i)))
                 .append('@').append(getObjectX(i)).append(',').append(getObjectY(i)).append("; ");
            }
        }
        return b.length() == 0 ? "nothing" : b.toString().trim();
    }

    private String jobStatus() {
        if (job == null) { return "{\"active\":false,\"last\":" + str(jobEnd) + "}"; }
        int[] wp = job[jobAt];
        return "{\"active\":true,\"at\":" + jobAt + ",\"of\":" + job.length + ",\"to\":[" + wp[0] + "," + wp[1]
            + "],\"x\":" + getX() + ",\"y\":" + getY() + ",\"idle\":" + (System.currentTimeMillis() - jobMoved) + "}";
    }

    /* ---------------- menus and hand-over ---------------- */

    /*
     *   answerMatch <text...>
     * Answer the open menu with the first option containing the text. The
     * option index of a dialogue changes with quest state; its words do not.
     */
    private String answerMatch(String[] args) {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < args.length; i++) { if (i > 0) { t.append(' '); } t.append(args[i]); }
        String want = t.toString().toLowerCase();
        if (!isQuestMenu()) { return "null"; }
        String[] opts = questMenuOptions();
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] != null && opts[i].toLowerCase().contains(want)) {
                answer(i);
                return "[" + i + "," + str(opts[i]) + "]";
            }
        }
        return "null";
    }

    /*
     *   runScript Name(arg,arg)
     * Hand the client over to an ordinary script, exactly as /start would --
     * the case being a bot that needs one thing done by hand (a trade, a nap,
     * a door) before it goes back to work. It answers first and switches a
     * moment later on a thread of its own, because the switch stops this
     * script, and a script cannot wait on its own stop.
     */
    private String runScript(String[] args) {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < args.length; i++) { if (i > 0) { t.append(' '); } t.append(args[i]); }
        final String request = t.toString().trim();
        if (request.length() == 0) { throw new IllegalArgumentException("runScript Name(args)"); }
        final Object client = this.rs;
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(500);
                    Method m = client.getClass().getDeclaredMethod("startScript", String.class);
                    m.setAccessible(true);
                    m.invoke(client, request);
                } catch (Throwable e) {
                    System.out.println("Agent: runScript " + request + " failed: " + e);
                }
            }
        }, "agent-handover");
        th.setDaemon(true);
        th.start();
        /* The port is released now, so the next script -- another Agent
           included -- can bind it the moment it starts. */
        try { listener.close(); } catch (IOException ignored) { }
        return str("starting " + request);
    }

    /* ---------------- find and act in one tick ---------------- */

    /*
     * Find an npc by id and act on it in the same tick.
     *
     * The client renumbers its npc array on every update packet, so an index
     * handed out by one request is meaningless by the next one -- ask for the
     * combat instructor, talk to that index a tick later, and you get whoever
     * inherited the number, which on Tutorial Island is the controls guide
     * standing twenty tiles away. Finding and acting have to happen inside one
     * dispatch, so they do.
     */
    private String byId(String verb, String[] args) {
        int[] ids = ints(args, 0);
        int[] found = verb.equals("talkById") ? getNpcByIdNotTalk(ids) : getNpcById(ids);
        if (found[0] == -1) { return "null"; }
        if (verb.equals("talkById")) { talkToNpc(found[0]); } else { attackNpc(found[0]); }
        return "[" + found[0] + "," + found[1] + "," + found[2] + "]";
    }

    /*
     *   castById <spell> <npc id> [npc id ...]
     * Same reason as byId(): a spell aimed at a stale index hits whatever
     * inherited the number.
     */
    private String castById(String[] args) {
        int spell = Integer.parseInt(args[0]);
        int[] found = getNpcById(ints(args, 1));
        if (found[0] == -1) { return "null"; }
        mageNpc(found[0], spell);
        return "[" + found[0] + "," + found[1] + "," + found[2] + "]";
    }

    /*   pickupById <item id> [...]    the nearest ground item of those ids. */
    private String pickupById(String[] args) {
        int[] found = getItemById(ints(args, 0));
        if (found[0] == -1) { return "null"; }
        pickupItem(found[0], found[1], found[2]);
        return "[" + found[0] + "," + found[1] + "," + found[2] + "]";
    }

    /*   objectById <object id> [...]  primary action on the nearest one. */
    private String objectById(String[] args) {
        int[] found = getObjectById(ints(args, 0));
        if (found[0] == -1) { return "null"; }
        atObject(found[1], found[2]);
        return "[" + found[0] + "," + found[1] + "," + found[2] + "]";
    }

    private static int[] ints(String[] args, int from) {
        int[] out = new int[Math.max(0, args.length - from)];
        for (int i = from; i < args.length; i++) { out[i - from] = Integer.parseInt(args[i]); }
        return out;
    }

    /* ---------------- reflection ---------------- */

    /*
     * Find a public method of this name whose parameters the supplied strings
     * can fill, and call it. Overloads are ranked, not taken in whatever order
     * reflection lists them: "5" fits both atObject(int) and say(String), and
     * picking the String one half the time is a bug that comes and goes with
     * the JVM. The fewer String parameters a match needed, the better it is.
     */
    private Object invoke(String name, String[] args) throws Exception {
        Method[] all = Script.class.getMethods();
        Method best = null, varargs = null;
        Object[] bestVals = null;
        int bestScore = Integer.MAX_VALUE;
        for (Method m : all) {
            if (!m.getName().equals(name)) { continue; }
            Class<?>[] p = m.getParameterTypes();
            if (m.isVarArgs() && p.length == 1) { varargs = m; continue; }
            if (p.length != args.length) { continue; }
            Object[] vals = new Object[p.length];
            boolean ok = true;
            int score = 0;
            for (int j = 0; j < p.length && ok; j++) {
                vals[j] = coerce(p[j], args[j]);
                ok = vals[j] != null;
                if (p[j] == String.class) { score++; }
            }
            if (ok && score < bestScore) { best = m; bestVals = vals; bestScore = score; }
        }
        if (best != null) { return best.invoke(Modifier.isStatic(best.getModifiers()) ? null : this, bestVals); }
        if (varargs != null) {
            Class<?> el = varargs.getParameterTypes()[0].getComponentType();
            Object arr = Array.newInstance(el, args.length);
            for (int i = 0; i < args.length; i++) { Array.set(arr, i, coerce(el, args[i])); }
            return varargs.invoke(Modifier.isStatic(varargs.getModifiers()) ? null : this, new Object[] { arr });
        }
        throw new NoSuchMethodException(name + "/" + args.length + " -- try: help " + name);
    }

    private static Object coerce(Class<?> type, String s) {
        try {
            if (type == int.class)     { return Integer.valueOf(Integer.parseInt(s)); }
            if (type == long.class)    { return Long.valueOf(Long.parseLong(s)); }
            if (type == double.class)  { return Double.valueOf(Double.parseDouble(s)); }
            if (type == boolean.class) {
                if (s.equals("1") || s.equalsIgnoreCase("true"))  { return Boolean.TRUE; }
                if (s.equals("0") || s.equalsIgnoreCase("false")) { return Boolean.FALSE; }
                return null;
            }
            if (type == String.class)  { return s; }
            /* Arrays as comma lists: OfferItems 10,546 100,27 */
            if (type == int[].class) {
                String[] parts = s.split(",");
                int[] out = new int[parts.length];
                for (int i = 0; i < parts.length; i++) { out[i] = Integer.parseInt(parts[i].trim()); }
                return out;
            }
            if (type == String[].class) { return s.split(","); }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /*   help [prefix]   name(param types) -> return type, sorted. */
    private static String help(String prefix) {
        TreeSet<String> out = new TreeSet<String>();
        String low = prefix.toLowerCase();
        for (Method m : Script.class.getMethods()) {
            if (m.getDeclaringClass() == Object.class) { continue; }
            if (low.length() > 0 && !m.getName().toLowerCase().startsWith(low)) { continue; }
            StringBuilder b = new StringBuilder(m.getName()).append('(');
            Class<?>[] p = m.getParameterTypes();
            for (int i = 0; i < p.length; i++) { if (i > 0) { b.append(','); } b.append(p[i].getSimpleName()); }
            b.append(") -> ").append(m.getReturnType().getSimpleName());
            out.add(b.toString());
        }
        String[] synth = { "state()", "scene(radius,[names])", "inv()", "bank()", "shop()", "trade()", "menu()",
            "events([after],[max])", "waitEvent(ms,text|text)", "until(ms,method,args...,op,value)",
            "do(cmd ; cmd ; ...)", "walkPath(x,y,...)", "job()", "jobActive()", "cancel()", "answerMatch(text)",
            "runScript(Name(args))", "talkById(ids)", "attackById(ids)", "castById(spell,ids)",
            "pickupById(ids)", "objectById(ids)", "ping()", "help([prefix])" };
        for (String s : synth) {
            if (low.length() == 0 || s.toLowerCase().startsWith(low)) { out.add("* " + s); }
        }
        return json(out.toArray(new String[out.size()]));
    }

    /* Client fields the API has no getter for, read the only way a script in
       the default package can: by name. Read-only, and on the script thread. */
    private Object field(String name) {
        try {
            Field f = this.rs.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(this.rs);
        } catch (Throwable t) {
            return null;
        }
    }

    private int fieldInt(String name) {
        Object o = field(name);
        return o instanceof Integer ? ((Integer) o).intValue() : 0;
    }

    /* ---------------- JSON ---------------- */

    private static String num(String s) {
        try { return String.valueOf(Long.parseLong(s)); } catch (Exception e) { return "0"; }
    }

    private static String str(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; s != null && i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') { b.append('\\').append(ch); }
            else if (ch == '\n') { b.append("\\n"); }
            else if (ch == '\r') { b.append("\\r"); }
            else if (ch == '\t') { b.append("\\t"); }
            else if (ch < 0x20 || ch > 0x7e) { b.append(String.format("\\u%04x", (int) ch)); }
            else { b.append(ch); }
        }
        return b.append('"').toString();
    }

    private static String json(Object o) {
        if (o == null) { return "null"; }
        if (o instanceof String) { return str((String) o); }
        if (o instanceof Boolean || o instanceof Number) { return o.toString(); }
        if (o instanceof Character) { return str(o.toString()); }
        if (o.getClass().isArray()) {
            StringBuilder b = new StringBuilder("[");
            int n = Array.getLength(o);
            for (int i = 0; i < n; i++) { if (i > 0) { b.append(','); } b.append(json(Array.get(o, i))); }
            return b.append(']').toString();
        }
        return str(o.toString());
    }

    /* ---------------- the composite views ---------------- */

    /**
     * Everything about the character itself, in one round trip. Levels are
     * sent as two flat arrays rather than named fields: the far end already
     * knows the skill order, and this keeps the line short.
     */
    private String state() {
        StringBuilder b = new StringBuilder("{");
        b.append("\"x\":").append(getX());
        b.append(",\"y\":").append(getY());
        b.append(",\"plane\":").append(getY() / 944);
        b.append(",\"hp\":").append(getHpPercent());
        b.append(",\"hits\":[").append(getCurrentLevel(3)).append(',').append(getLevel(3)).append(']');
        b.append(",\"fatigue\":").append(getFatigue());
        b.append(",\"combat\":").append(inCombat());
        b.append(",\"fightMode\":").append(getFightMode());
        b.append(",\"walking\":").append(isWalking());
        b.append(",\"sleeping\":").append(isSleeping());
        b.append(",\"banking\":").append(isBanking());
        b.append(",\"shop\":").append(isShopOpen());
        b.append(",\"trade\":").append(isInTradeOffer() || isInTradeConfirm());
        b.append(",\"menu\":").append(isQuestMenu());
        b.append(",\"loggedIn\":").append(isLoggedIn());
        b.append(",\"world\":").append(getWorld());
        b.append(",\"empty\":").append(getEmptySlots());
        b.append(",\"prayers\":[");
        for (int i = 0, w = 0; i < getPrayerCount(); i++) {
            if (isPrayerEnabled(i)) { if (w++ > 0) { b.append(','); } b.append(i); }
        }
        b.append("],\"job\":").append(jobStatus());
        synchronized (events) { b.append(",\"seq\":").append(seq[0]); }
        b.append(",\"cur\":[");
        for (int i = 0; i < 18; i++) { if (i > 0) { b.append(','); } b.append(getCurrentLevel(i)); }
        b.append("],\"lvl\":[");
        for (int i = 0; i < 18; i++) { if (i > 0) { b.append(','); } b.append(getLevel(i)); }
        b.append("],\"inv\":[");
        int n = getInventoryCount();
        for (int i = 0; i < n; i++) {
            if (i > 0) { b.append(','); }
            b.append('[').append(i).append(',').append(getInventoryId(i))
             .append(',').append(getInventoryStack(i)).append(']');
        }
        return b.append("]}").toString();
    }

    /**   [slot, id, amount, equipped, "name", "first command"] */
    private String inv() {
        StringBuilder b = new StringBuilder("[");
        int n = getInventoryCount();
        for (int i = 0; i < n; i++) {
            if (i > 0) { b.append(','); }
            b.append('[').append(i).append(',').append(getInventoryId(i)).append(',').append(getInventoryStack(i))
             .append(',').append(isItemEquipped(i)).append(',').append(str(getItemName(i)))
             .append(',').append(str(getItemCommand(i))).append(']');
        }
        return b.append(']').toString();
    }

    /**   {"open":bool, "items":[[slot, id, amount, "name"], ...]} */
    private String bank() {
        StringBuilder b = new StringBuilder("{\"open\":").append(isBanking()).append(",\"items\":[");
        int[] counts = (int[]) field("bankItemsCount");
        int n = getBankSize();
        for (int i = 0; i < n; i++) {
            int id = getBankId(i);
            if (i > 0) { b.append(','); }
            b.append('[').append(i).append(',').append(id).append(',')
             .append(counts != null && i < counts.length ? counts[i] : CountInBank(id))
             .append(',').append(str(getItemNameId(id))).append(']');
        }
        return b.append("]}").toString();
    }

    /**   {"open":bool, "items":[[slot, id, stock, buy, sell, "name"], ...]} */
    private String shop() {
        StringBuilder b = new StringBuilder("{\"open\":").append(isShopOpen()).append(",\"items\":[");
        int[] ids = (int[]) field("shopItems");
        if (isShopOpen() && ids != null) {
            for (int i = 0, w = 0; i < ids.length; i++) {
                int id = getShopItemId(i);
                if (id < 0) { continue; }
                if (w++ > 0) { b.append(','); }
                b.append('[').append(i).append(',').append(id).append(',').append(getShopItemAmount(i))
                 .append(',').append(ShopBuyPrice(id)).append(',').append(ShopSellPrice(id))
                 .append(',').append(str(getItemNameId(id))).append(']');
            }
        }
        return b.append("]}").toString();
    }

    /**
     * Both sides of a trade, offer or confirm screen. The two screens keep
     * separate copies in the client, and the confirm copy is the one that
     * matters -- it is what the other side actually agreed to.
     */
    private String trade() {
        boolean offer = isInTradeOffer(), confirm = isInTradeConfirm();
        StringBuilder b = new StringBuilder("{\"offer\":").append(offer).append(",\"confirm\":").append(confirm);
        b.append(",\"with\":").append(str(GetTradeOpponentName()));
        b.append(",\"weAccepted\":").append(hasLocalAcceptedTrade()).append(",\"theyAccepted\":").append(hasRemoteAcceptedTrade());
        if (confirm) {
            b.append(",\"ours\":").append(items("tradeConfirmItems", "tradeConfirmItemsCount", "tradeConfirmItemCount"));
            b.append(",\"theirs\":").append(items("tradeConfirmOtherItems", "tradeConfirmOtherItemsCount", "tradeConfirmOtherItemCount"));
        } else {
            b.append(",\"ours\":").append(items("tradeMyItems", "tradeMyItemsCount", "tradeMyItemCount"));
            b.append(",\"theirs\":").append(items("tradeOtherItems", "tradeOtherItemsCount", "tradeOtherItemCount"));
        }
        return b.append('}').toString();
    }

    private String items(String idsField, String countsField, String nField) {
        int[] ids = (int[]) field(idsField), counts = (int[]) field(countsField);
        int n = fieldInt(nField);
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; ids != null && counts != null && i < n && i < ids.length; i++) {
            if (i > 0) { b.append(','); }
            b.append('[').append(ids[i]).append(',').append(counts[i]).append(',').append(str(getItemNameId(ids[i]))).append(']');
        }
        return b.append(']').toString();
    }

    /**   {"open":bool, "options":["...", ...]} -- answer by index or answerMatch. */
    private String menu() {
        boolean open = isQuestMenu();
        return "{\"open\":" + open + ",\"options\":" + (open ? json(questMenuOptions()) : "[]") + "}";
    }

    /**
     * The world within `radius` tiles, as arrays of flat tuples.
     *
     * Tuples, not objects with keys, because the key names would be most of
     * the bytes. A scene of 180 entities is a couple of kilobytes this way
     * and comfortably inside the packet ceiling; spelled out with field names
     * it is four times that for no extra information. `names` appends each
     * entity's name for a driver that does not carry the def tables.
     *
     *   npc    [index, id, x, y, combatLevel, inCombat, ("name")]
     *   obj    [id, x, y, ("name")]
     *   wall   [id, x, y, ("name")]
     *   item   [id, x, y, ("name")]
     *   player [index, pid, x, y, combatLevel, "name"]
     */
    private String scene(int radius, boolean names) {
        StringBuilder b = new StringBuilder("{\"x\":");
        b.append(getX()).append(",\"y\":").append(getY()).append(",\"r\":").append(radius);

        b.append(",\"npc\":[");
        int n = countNpcs(), w = 0;
        for (int i = 0; i < n; i++) {
            if (distanceTo(getNpcX(i), getNpcY(i)) > radius) { continue; }
            if (w++ > 0) { b.append(','); }
            b.append('[').append(i).append(',').append(getNpcId(i)).append(',')
             .append(getNpcX(i)).append(',').append(getNpcY(i)).append(',')
             .append(getNpcCombatLevel(i)).append(',').append(isNpcInCombat(i));
            if (names) { b.append(',').append(str(NpcName(getNpcId(i)))); }
            b.append(']');
        }

        b.append("],\"obj\":[");
        n = getObjectCount(); w = 0;
        for (int i = 0; i < n; i++) {
            if (distanceTo(getObjectX(i), getObjectY(i)) > radius) { continue; }
            if (w++ > 0) { b.append(','); }
            b.append('[').append(getObjectId(i)).append(',').append(getObjectX(i)).append(',').append(getObjectY(i));
            if (names) { b.append(',').append(str(getObjectName(getObjectId(i)))); }
            b.append(']');
        }

        b.append("],\"wall\":[");
        n = getWallObjectCount(); w = 0;
        for (int i = 0; i < n; i++) {
            if (distanceTo(getWallObjectX(i), getWallObjectY(i)) > radius) { continue; }
            if (w++ > 0) { b.append(','); }
            b.append('[').append(getWallObjectId(i)).append(',').append(getWallObjectX(i)).append(',').append(getWallObjectY(i));
            if (names) { b.append(',').append(str(WallObjectName(getWallObjectId(i)))); }
            b.append(']');
        }

        b.append("],\"item\":[");
        n = getGroundItemCount(); w = 0;
        for (int i = 0; i < n; i++) {
            if (distanceTo(getItemX(i), getItemY(i)) > radius) { continue; }
            if (w++ > 0) { b.append(','); }
            b.append('[').append(getGroundItemId(i)).append(',').append(getItemX(i)).append(',').append(getItemY(i));
            if (names) { b.append(',').append(str(getItemNameId(getGroundItemId(i)))); }
            b.append(']');
        }

        b.append("],\"player\":[");
        n = countPlayers(); w = 0;
        for (int i = 0; i < n; i++) {
            if (distanceTo(getPlayerX(i), getPlayerY(i)) > radius) { continue; }
            if (w++ > 0) { b.append(','); }
            b.append('[').append(i).append(',').append(getPlayerPID(i)).append(',')
             .append(getPlayerX(i)).append(',').append(getPlayerY(i)).append(',')
             .append(getPlayerCombatLevel(i)).append(',').append(str(getPlayerName(i))).append(']');
        }
        return b.append("]}").toString();
    }
}

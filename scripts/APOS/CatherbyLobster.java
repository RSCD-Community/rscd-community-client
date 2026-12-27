/**
 * Lobster fishing at Catherby, banking in Catherby.
 *
 * Why Catherby: of the seventeen cage spots in the world it is the only one
 * with a bank in a sane walk. Spot 194 at (409,504) is fished from (409,503),
 * 41 steps from the bankers along one straight run east down y497, and
 * nothing on the way is aggressive at any level. The runners-up, measured
 * with tools/route.py from every spot's standable neighbours to every
 * banker: the spot at (605,468) is 132 steps from Ardougne's north bank;
 * every other one (the Ardougne harbour row, Karamja, the guild, the south
 * coast) has water or a shut door between it and any bank at all.
 *
 * Why the cage and not the harpoon, which is the same object's other option:
 *
 *   catch chance is 30 + (fishing level - requirement), capped at 70, and the
 *   fish is drawn at random from everything you qualify for BEFORE that roll.
 *   The harpoon draws from tuna (35) and swordfish (50), so at 50 fishing it
 *   averages 33 experience a click. The cage only ever offers lobster (40),
 *   which at 50 is 36 a click and climbs from there, and it stays ahead of
 *   the shark harpoon all the way to 99: lobster's 90 at 70% is 63 a try,
 *   shark's 110 at 53% (fishing 99) is 58.
 *
 * Why it re-casts on the server's reply rather than a timer: an attempt is
 * a ShortEvent, exactly 1.5 seconds, and a click while it runs is dropped.
 * Sleeping a fixed 1.2-1.8s after each click lands about half the clicks in
 * the dead window and wastes the rest of the ones that do not. Waiting for
 * "You catch" / "You fail" and clicking straight away puts every attempt
 * back to back, with a 3s fallback in case a reply is lost.
 *
 * Needs a lobster pot and a sleeping bag, and nothing else in the pack: the
 * other 28 slots are lobster. No bait, so there is nothing to run out of but
 * space. Raw lobster is banked as is; cooking it is a separate job.
 */
public class CatherbyLobster extends Script {

    private static final int LOBSTER_POT = 375;
    private static final int SLEEPING_BAG = 1263;
    private static final int CAGE_SPOT = 194;
    private static final int RAW_LOBSTER = 372;
    private static final int SKILL_FISHING = 10;
    private static final int LOBSTER_XP = 90;

    /* Catherby's bankers are 95, the same id Draynor and Falador use. */
    private static final int[] BANKER = { 95 };

    private static final int SPOT_X = 409, SPOT_Y = 504;
    private static final int STAND_X = 409, STAND_Y = 503;

    /* Spot end first, the last one inside the bank. Sampled every sixth tile
       from tools/route.py 409 503 437 495, which honours the diagonal wall
       bits; the bank doorway is the dog-leg back from x439. */
    private static final int[][] WAY = {
        { 409, 503 }, { 410, 498 }, { 415, 497 }, { 421, 497 },
        { 427, 497 }, { 433, 497 }, { 439, 497 }, { 437, 495 }
    };

    /** A banker this close is a talk: the click walks the last few tiles
        itself. Further than this the route is the way there, because a talk
        from across town has the client path round whatever walls it finds. */
    private static final int BANKER_REACH = 4;

    /** How long to trust that a cast is still in flight with no reply. */
    private static final long CAST_TIMEOUT = 3000L;

    private long started;
    private long castTime;
    private boolean casting;
    private int caught, missed, banked, trips;
    private long pulseTime;

    public CatherbyLobster(Extension ex) {
        super(ex);
    }

    public void init(String params) {
        started = System.currentTimeMillis();
        caught = missed = banked = trips = 0;
        casting = false;
        log("Lobster at Catherby. Fishing " + getLevel(SKILL_FISHING) + ".");
    }

    public int main() {
        if (getInventoryCount() == 0) {
            return 1000;   // inventory packet has not arrived yet
        }
        if (System.currentTimeMillis() >= pulseTime) {
            pulseTime = System.currentTimeMillis() + 20000L;
            log("pulse " + getX() + "," + getY() + " inv=" + getInventoryCount()
                + " lob=" + getInventoryCount(RAW_LOBSTER) + " fat=" + getFatigue()
                + " menu=" + isQuestMenu() + " bank=" + isBanking()
                + " fishing=" + getLevel(SKILL_FISHING));
        }
        if (isSleeping()) {
            return random(1000, 2000);
        }
        if (getFatigue() > 90) {
            if (getInventoryCount(SLEEPING_BAG) < 1) {
                log("Fatigued with no sleeping bag - stopping.");
                return 60000;
            }
            useSleepingBag();
            return random(2000, 3000);
        }
        if (isBanking()) {
            return bankStep();
        }
        if (isQuestMenu()) {
            answer(0);
            return random(1500, 2500);
        }
        if (getInventoryCount(LOBSTER_POT) < 1) {
            log("No lobster pot - stopping.");
            return 60000;
        }
        return getEmptySlots() > 0 ? toShore() : toBank();
    }

    // ---------------------------------------------------------- outbound --

    /** Room in the pack: get to the spot and keep the cage going. */
    private int toShore() {
        if (distanceTo(STAND_X, STAND_Y) <= 2) {
            long now = System.currentTimeMillis();
            if (casting && now - castTime < CAST_TIMEOUT) {
                return 100;   // the reply re-arms us; poll fast so it is acted on at once
            }
            int[] spot = getObjectById(CAGE_SPOT);
            if (spot[0] == -1 || distanceTo(spot[1], spot[2]) > 3) {
                walkTo(STAND_X, STAND_Y);
                return random(800, 1200);
            }
            /* Second option on the spot -- the first is the harpoon. */
            atObject2(spot[1], spot[2]);
            casting = true;
            castTime = now;
            return 150;
        }
        casting = false;
        return follow(0);
    }

    // ----------------------------------------------------------- inbound --

    /** Pack is full: reach a banker, from wherever this happens to be. */
    private int toBank() {
        casting = false;
        int[] banker = getNpcByIdNotTalk(BANKER);
        if (banker[0] != -1 && distanceTo(banker[1], banker[2]) <= BANKER_REACH) {
            talkToNpc(banker[0]);
            return random(2500, 3500);
        }
        return follow(WAY.length - 1);
    }

    private int bankStep() {
        int count = getInventoryCount(RAW_LOBSTER);
        if (count > 0) {
            deposit(RAW_LOBSTER, count);
            banked += count;
            ++trips;
            if (trips % 5 == 0) {
                report();
            }
            return random(600, 1000);
        }
        closeBank();
        return random(800, 1200);
    }

    // ----------------------------------------------------------- walking --

    private int nearestWaypoint() {
        int nearest = 0;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < WAY.length; ++i) {
            int d = distanceTo(WAY[i][0], WAY[i][1]);
            if (d < best) {
                best = d;
                nearest = i;
            }
        }
        return nearest;
    }

    /**
     * Walk towards WAY[goal], one waypoint at a time.
     *
     * Progress is measured against the world, not remembered: whichever
     * waypoint we are nearest to is where we are, so being logged back in,
     * or simply started half way along, all behave the same. The route is a
     * straight line, so nearest-waypoint never picks the wrong end of it.
     */
    private int follow(int goal) {
        int nearest = nearestWaypoint();
        int best = distanceTo(WAY[nearest][0], WAY[nearest][1]);
        if (best > 20) {
            log("Lost at " + getX() + "," + getY() + " - nearest waypoint " + best + " tiles off.");
            return 10000;
        }
        int next = nearest;
        if (best <= 2) {
            next = nearest < goal ? nearest + 1
                 : nearest > goal ? nearest - 1 : goal;
        }
        /* Walking to where we already stand is a click the client throws
           away, and a caller that keeps asking for it never moves again. */
        if (next == nearest && best == 0) {
            return random(600, 1000);
        }
        if (!isWalking()) {
            walkTo(WAY[next][0], WAY[next][1]);
        }
        return random(1000, 1600);
    }

    // --------------------------------------------------------- reporting --

    private void report() {
        long mins = Math.max(1L, (System.currentTimeMillis() - started) / 60000L);
        int gained = caught * LOBSTER_XP;   // the API has no xp getter; every catch is the same 90
        int tries = caught + missed;
        log(trips + " trips, " + banked + " banked (" + (banked * 60L / mins) + "/hr), "
            + gained + " xp (" + (gained * 60L / mins) + "/hr), catch "
            + (tries == 0 ? 0 : caught * 100 / tries) + "% of " + tries
            + ", fishing " + getLevel(SKILL_FISHING) + ", " + mins + " mins.");
    }

    public void onServerMessage(String str) {
        if (str.indexOf("You catch a") != -1) {
            ++caught;
            casting = false;
        } else if (str.indexOf("You fail to catch") != -1) {
            ++missed;
            casting = false;
        } else if (str.indexOf("You attempt") == -1) {
            log("server: " + str);
        }
    }

    public void paint() {
        drawString("CatherbyLobster  trips " + trips + "  banked " + banked, 115, 40, 1, 0xFFFFFF);
    }

    private void log(String words) {
        System.out.println("[CatherbyLobster] " + words);
    }
}

import org.rscdaemon.client.*;
import org.rscdaemon.client.entityhandling.EntityHandler;
import org.rscdaemon.client.entityhandling.defs.ItemDef;

/**
 * BloodRunner - blood runes at the altar in the Red Dragons' pen, level 37
 * wilderness, by way of the Ardougne lever.
 *
 * THE LOOP. Ardougne north bank, the lever house, pull: the lever drops you
 * in a three-by-three room of the Deserted Keep. Open the door, cut two webs,
 * walk west along the members fence to its gate at (111,142), south to the
 * pen gate at (140,180), and through the pen to the altar. Then all of it
 * backwards and pull the keep's own lever, which lands back in Ardougne.
 * That is the shortest wilderness walk to this altar from any bank, and the
 * only one that does not spend thirty tiles beside a dragon before the pen.
 *
 * DEATH. The respawn is Lumbridge. The walk from there to Ardougne is long
 * and gated, so a dead runner does not make it: it walks to Edgeville bank,
 * kits up, goes north to the pen from the south, and leaves by the keep, so
 * the recovery trip is a real trip that ends in Ardougne like any other.
 *
 * WHAT IT CARRIES, AND WHY IT IS EXACTLY THIS. A death keeps the three most
 * valuable unstacked items, by base price: rune axe 12800, blood talisman
 * 200, anti-dragon shield 20. Everything else carried must sit under 20 or
 * it pushes the shield out of the three, so the food is gnome cooking
 * (chocolate bombs and toad legs are worth 2 and heal 15) and the sleeping
 * bag (30) never leaves the bank -- the runner sleeps at the counter between
 * trips instead. Essence is 4 and changes nothing. Blood runes stack, and a
 * stack is never kept, so a death on the way home costs the load.
 *
 * The axe cuts webs from the pack: the server lets any weapon-slot item cut
 * a web without being wielded, and a cut is a coin flip, so it just retries.
 * A cut web grows back after 31 seconds, which is plenty to walk through.
 *
 * PRAYER. With prayer 37 the runner turns on Paralyze Monster whenever a
 * fight starts and for the whole time it is inside the pen. That prayer stops
 * an npc's attack outright, and with the anti-dragon shield in hand a red
 * dragon's fire does nothing either, so the pen stops being the dangerous
 * part. Outside the pen and out of a fight it is switched off: it spends a
 * point every 3.3 seconds, and 37 points is two minutes. The points are
 * topped up at the altar in Ardougne, a short step off the walk from the
 * bank to the lever, so every trip starts with all of them. Below 37 none of
 * this happens and the runner relies on avoidance alone, as before.
 *
 * MONSTERS. This script never fights. An aggressive npc only attacks a
 * player standing beside it, and the wilderness waives the combat-level
 * immunity, so every one on the list below is a threat to a level-21 runner.
 * Each tick it looks at where they actually are: it will not walk towards a
 * waypoint one of them is standing near, it backs off from one that comes
 * close, and if something does catch it, it runs and eats. A Red Dragon in
 * reach of a 22-hits character is two or three hits, and Classic will not
 * let you out of a fight for three rounds, so the avoidance is the defence
 * and food is the backup, not the other way round. Waiting costs minutes; a
 * fight costs the load and a walk from Lumbridge.
 *
 * Routes are tools/route.py output, sampled. Every obstacle is the server's:
 * door 2 at (180,127), web 24 at (181,122) and (176,107), members gate 347
 * at (111,142) which moves you across the y=141/142 fence, pen gate 93 at
 * (140,180), levers 348 (621,596) and 349 (180,129).
 */
public final class BloodRunner extends Script
{
	private static final int HITS = 3;
	private static final int RUNECRAFT = 18;

	private static final int PURE_ESSENCE = 1305;
	private static final int BLOOD_RUNE = 619;
	private static final int TALISMAN = 1302;
	private static final int RUNE_AXE = 405;
	private static final int SHIELD = 420;
	private static final int SLEEPING_BAG = 1263;

	private static final int PRAYER = 5;
	private static final int PARALYZE_MONSTER = 12;
	private static final int PARALYZE_LEVEL = 37;

	/* The Ardougne altar, and the walk to it from the bank (tools/route.py).
	   The way on to the lever rejoins ARDY at (587,590). */
	private static final int PRAY_ALTAR_X = 577, PRAY_ALTAR_Y = 591;
	private static final int[][] TO_PRAY_ALTAR = { {580,575},{581,571},{586,571},{586,576},{586,581},
		{586,586},{587,590},{585,591},{580,591},{578,591} };

	/* Best first: the two that heal 15, then 12, then the battas at 11.
	   All are worth 2, so any mix keeps the shield. */
	private static final int[] FOOD = { 907, 910, 908, 909, 901, 902, 904, 905, 906 };
	private static final int FOOD_CARRIED = 3;
	private static final int PACK_SLOTS = 30;

	/** Sleep at the bank above this, so a trip never needs the bag. */
	private static final int SLEEP_AT = 60;

	private static final int[] BANKERS = { 95, 224, 268, 485, 540, 617 };

	/* Every aggressive npc whose box touches one of the routes, and how close
	   one may be to the next waypoint before the runner waits for it. */
	private static final int RED_DRAGON = 201;
	private static final int[] DANGER = {
		RED_DRAGON,
		243,                          // grey wolf: members fence, Ardougne lever path
		295,                          // animated axe: the keep
		104, 594,                     // moss giant
		40, 45, 46, 179, 195,         // skeletons
		41, 52, 68, 180, 214,         // zombies
		190 };                        // chaos dwarf

	/* --------------------------------------------------------- the routes -- */

	private static final int[][] ARDY = { {580,575},{581,571},{586,571},{586,576},{586,581},{586,586},
		{587,590},{587,595},{587,600},{589,603},{594,603},{596,600},{598,597},{601,595},{606,595},
		{611,595},{615,596},{619,597},{621,597} };

	private static final int[][] KEEP1 = { {180,126},{180,124},{181,123} };

	private static final int[][] KEEP2 = { {181,121},{179,119},{179,115},{179,111},{178,108},{176,108} };

	private static final int[][] FENCE = { {176,106},{175,102},{172,104},{170,107},{170,112},{170,117},
		{170,122},{170,127},{168,130},{168,135},{168,140},{163,140},{158,140},{154,141},{149,141},
		{144,141},{139,141},{134,141},{129,141},{124,141},{119,141},{114,141},{111,141} };

	private static final int[][] SOUTH = { {111,143},{111,148},{112,152},{112,157},{112,162},{112,167},
		{113,171},{113,176},{115,179},{120,179},{125,179},{130,179},{135,179},{140,179} };

	private static final int[][] PEN = { {140,181},{140,185},{140,189},{140,193},{140,197},{140,201},
		{142,203},{142,207},{143,210},{146,211},{149,212},{152,212} };

	/* Death recovery: Lumbridge to Edgeville bank, then Edgeville to the pen gate. */
	private static final int[][] LUMB = { {122,647},{123,642},{125,638},{130,637},{132,633},{134,629},
		{134,623},{134,617},{138,615},{138,609},{138,603},{138,597},{144,597},{148,595},{153,594},
		{159,594},{165,594},{171,594},{177,594},{178,589},{178,583},{178,577},{178,571},{178,565},
		{178,559},{180,555},{180,549},{183,546},{183,540},{186,537},{190,535},{193,532},{199,532},
		{204,531},{207,528},{210,525},{211,520},{213,516},{215,512},{215,506},{215,500},{215,494},
		{215,488},{215,482},{215,476},{218,473},{221,470},{224,467},{224,461},{223,456},{223,450},
		{220,447},{216,447} };

	private static final int[][] EDGE = { {216,447},{211,446},{209,442},{207,438},{204,435},{198,435},
		{193,434},{190,431},{190,425},{189,420},{189,414},{190,409},{190,403},{190,397},{190,391},
		{190,385},{190,379},{190,373},{190,367},{190,361},{190,355},{190,349},{190,343},{190,337},
		{191,332},{191,326},{191,320},{191,314},{191,308},{191,302},{191,296},{191,290},{190,285},
		{190,279},{190,273},{190,267},{190,261},{190,255},{190,249},{190,243},{189,238},{188,233},
		{186,229},{186,223},{186,217},{186,211},{186,205},{186,199},{186,193},{186,187},{186,181},
		{186,175},{180,175},{174,175},{168,175},{162,175},{156,175},{151,176},{147,178},{142,179},
		{140,179} };

	private static final int ARDY_BANK_X = 580, ARDY_BANK_Y = 575;
	private static final int EDGE_BANK_X = 216, EDGE_BANK_Y = 447;
	private static final int ALTAR_X = 152, ALTAR_Y = 209;

	/* ---------------------------------------------------------- the zones -- */

	/* Where the runner is decides what it does next, so a restart anywhere on
	   the loop picks up where it stands. The keep's three small rooms are
	   tested before the big strip north of the fence that contains them. */
	private boolean inRoom()     { return in( 179, 181, 127, 129 ); }
	private boolean inPass1()    { return in( 175, 186, 122, 131 ) && ! inRoom(); }
	private boolean inPass2()    { return in( 172, 181, 107, 121 ); }
	private boolean inNorth()    { return in( 51, 335, 96, 141 ) && ! inPass2() && ! inPass1() && ! inRoom(); }
	private boolean inPen()      { return in( 126, 163, 181, 219 ); }
	private boolean inSouth()    { return in( 51, 335, 142, 470 ) && ! inPen(); }
	private boolean inArdougne() { return getX() >= 500 && getY() > 500 && getY() < 700; }
	private boolean inMainland() { return getX() < 400 && getY() > 470 && getY() < 944; }

	private boolean in( int x1, int x2, int y1, int y2 )
	{
		int x = getX(), y = getY();
		return x >= x1 && x <= x2 && y >= y1 && y <= y2;
	}

	/* ----------------------------------------------------------- the state -- */

	private int trips, bound, deaths, waits;
	private long started, pulseTime, waitLogTime, actionTime, waitingSince;
	private String lastWaitOn = "";

	/* The route being walked, which way, and how far along. Progress is held
	   rather than re-derived from the nearest waypoint every tick: FENCE and
	   SOUTH both bend, and a nearest-waypoint walk on a bend sets off the
	   wrong way. */
	private int[][] legRoute;
	private boolean legForward;
	private int legIndex = -1;

	private int bindStart = -1;

	/* Clicks on the Ardougne altar since the last bank. A few is plenty; past
	   that the trip goes on with what it has rather than standing there. */
	private int rechargeTries;
	private boolean foodlessNoted;
	private int strayReadings;

	/* A death sends no message the script sees, only a death screen and a
	   new position, so it is counted from the position: last seen in the
	   wilderness, now standing on the Lumbridge respawn. */
	private boolean wasInWild;

	/* Set when the altar refuses for want of the level, which is what a test
	   character below 77 meets. The trip turns round and walks home with the
	   essence, so the whole loop still gets walked; the next bank clears it. */
	private boolean refused;

	public BloodRunner( Extension ex )
	{
		super( ex );
	}

	@Override
	public void init( String params )
	{
		started = System.currentTimeMillis();
		log( "Runecrafting " + getLevel( RUNECRAFT ) + ", hits " + getCurrentLevel( HITS ) + "/" + getLevel( HITS )
			+ ", at " + getX() + "," + getY() + "." );
	}

	@Override
	public int main()
	{
		if ( getInventoryCount() == 0 && getX() == 0 )
		{
			return 1000;   // not in the world yet
		}

		if ( System.currentTimeMillis() >= pulseTime )
		{
			pulseTime = System.currentTimeMillis() + 20000L;
			log( "pulse " + getX() + "," + getY() + " " + where() + " ess=" + getInventoryCount( PURE_ESSENCE )
				+ " blood=" + getInventoryCount( BLOOD_RUNE ) + " food=" + getInventoryCount( FOOD )
				+ " hits=" + getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + " fat=" + getFatigue()
				+ " bank=" + isBanking() + " combat=" + inCombat() );
		}

		if ( isSleeping() )
		{
			return random( 800, 1200 );
		}

		if ( wasInWild && distanceTo( 122, 647 ) <= 4 )
		{
			deaths++;
			resetLeg();
			log( "Died - death " + deaths + ". Respawned in Lumbridge with "
				+ getInventoryCount( TALISMAN ) + " talisman, " + getInventoryCount( RUNE_AXE ) + " axe, "
				+ getInventoryCount( SHIELD ) + " shield. Walking to Edgeville." );
		}

		wasInWild = getY() < 427 || inRoom() || inPass1() || inPass2();

		if ( isBanking() )
		{
			return bankStep();
		}

		/* The prayer goes up before anything else, the flee included: the
		   retreat takes three rounds and those are the rounds it covers. */
		int prayed = prayer();

		/* The shield only stops dragonfire from the hand, not the pack, and a
		   runner handed one alongside another shield is easily left wearing
		   the wrong one. Worn whenever it is not, fight or no fight. */
		int shield = getInventoryIndex( SHIELD );

		if ( prayed == 0 && shield != -1 && ! isItemEquipped( shield ) && ! isBanking() )
		{
			log( "Wielding the anti-dragon shield." );
			wearItem( shield );
			return random( 800, 1200 );
		}

		if ( prayed != 0 )
		{
			return prayed;
		}

		/* A fight comes before everything: run, and eat while running. */
		if ( inCombat() )
		{
			return flee();
		}

		if ( getCurrentLevel( HITS ) <= getLevel( HITS ) - 15 && getInventoryCount( FOOD ) > 0 )
		{
			return eat();
		}

		if ( isQuestMenu() )
		{
			answer( 0 );
			return random( 1000, 1500 );
		}

		/* Nothing else may move while an action is still landing. */
		if ( System.currentTimeMillis() < actionTime )
		{
			return random( 200, 400 );
		}

		/* The bag only ever leaves the bank to be slept in, at the counter. */
		if ( getInventoryCount( SLEEPING_BAG ) > 0 && getFatigue() >= SLEEP_AT )
		{
			useSleepingBag();
			return random( 2500, 3500 );
		}

		boolean loaded = getInventoryCount( PURE_ESSENCE ) > 0 && ! refused;

		/* The client can report a nonsense position for a single tick -- far
		   off the map, mid-walk, nowhere near any route. Believe it on the
		   second reading, not the first. */
		if ( "?".equals( where() ) )
		{
			if ( ++strayReadings < 2 )
			{
				return random( 1500, 2500 );
			}
		}
		else
		{
			strayReadings = 0;
		}

		if ( inArdougne() )
		{
			return loaded && kitted() && getInventoryCount( SLEEPING_BAG ) == 0 ? toLever() : toBank( ARDY, false, ARDY_BANK_X, ARDY_BANK_Y );
		}

		if ( inMainland() )
		{
			if ( distanceTo( EDGE_BANK_X, EDGE_BANK_Y ) > 4 && ! nearLumbRoute() )
			{
				log( "On the mainland at " + getX() + "," + getY() + ", off every route - not walking blind." );
				return random( 8000, 12000 );
			}

			/* Lumbridge after a death, or the walk from there to Edgeville. */
			return toBank( LUMB, true, EDGE_BANK_X, EDGE_BANK_Y );
		}

		if ( loaded && ! kitted() )
		{
			log( "Carrying essence without the talisman and the axe at " + getX() + "," + getY() + " - stopping." );
			return 60000;
		}

		/* Edgeville bank itself sits inside the southern strip. */
		if ( inSouth() && ( ! loaded || getInventoryCount( SLEEPING_BAG ) > 0 ) && distanceTo( EDGE_BANK_X, EDGE_BANK_Y ) <= 20 )
		{
			return toBank( EDGE, false, EDGE_BANK_X, EDGE_BANK_Y );
		}

		if ( loaded )
		{
			if ( inRoom() )   return through( null, true, "door", 180, 127, 180, 126, true );
			if ( inPass1() )  return through( KEEP1, true, "web", 181, 122, 181, 121, false );
			if ( inPass2() )  return through( KEEP2, true, "web", 176, 107, 176, 106, false );
			if ( inNorth() )  return toGate( FENCE, true, 111, 142 );
			if ( inSouth() )  return toGate( nearer( SOUTH, EDGE ), true, 140, 180 );
			if ( inPen() )    return toAltar();
		}
		else
		{
			if ( inPen() )    return toGate( PEN, false, 140, 180 );
			if ( inSouth() )  return toGate( SOUTH, false, 111, 142 );
			if ( inNorth() )  return through( FENCE, false, "web", 176, 107, 176, 108, false );
			if ( inPass2() )  return through( KEEP2, false, "web", 181, 122, 181, 123, false );
			if ( inPass1() )  return through( KEEP1, false, "door", 180, 127, 180, 128, true );
			if ( inRoom() )   return pull( 180, 129 );
		}

		log( "Lost at " + getX() + "," + getY() + " (" + where() + ") - not walking blind." );
		return random( 8000, 12000 );
	}

	private String where()
	{
		if ( inRoom() ) return "keep-room";
		if ( inPass1() ) return "keep-pass1";
		if ( inPass2() ) return "keep-pass2";
		if ( inNorth() ) return "north";
		if ( inPen() ) return "pen";
		if ( inSouth() ) return "south";
		if ( inArdougne() ) return "ardougne";
		if ( inMainland() ) return "mainland";
		return "?";
	}

	/** The talisman and the axe are carried; without both a trip is pointless. */
	private boolean kitted()
	{
		return getInventoryCount( TALISMAN ) > 0 && getInventoryCount( RUNE_AXE ) > 0;
	}

	private boolean nearLumbRoute()
	{
		for ( int[] w : LUMB )
		{
			if ( distanceTo( w[0], w[1] ) <= 12 )
			{
				return true;
			}
		}

		return false;
	}

	private int[][] nearer( int[][] a, int[][] b )
	{
		return nearest( a ) <= nearest( b ) ? a : b;
	}

	private int nearest( int[][] route )
	{
		int best = Integer.MAX_VALUE;

		for ( int[] w : route )
		{
			best = Math.min( best, distanceTo( w[0], w[1] ) );
		}

		return best;
	}

	/* ------------------------------------------------------- the obstacles -- */

	/**
	 * Walk a route to an obstacle on a boundary, get it out of the way, and
	 * step through to the far tile. A web is cut with the axe; a door is
	 * opened. Whichever it is, once the far side is reached the zone changes
	 * and main() moves on.
	 */
	private int through( int[][] route, boolean forward, String what, int ox, int oy, int farX, int farY, boolean door )
	{
		if ( route != null && ! arrived( route, forward ) )
		{
			return walk( route, forward );
		}

		int id = getWallObjectIdFromCoords( ox, oy );
		boolean shut = door ? id == 2 : id == 24;

		if ( ! shut )
		{
			walkTo( farX, farY );
			return random( 1200, 1600 );
		}

		if ( threatened( ox, oy ) )
		{
			return random( 1500, 2500 );
		}

		if ( door )
		{
			atWallObject( ox, oy );
		}
		else
		{
			int axe = getInventoryIndex( RUNE_AXE );

			if ( axe == -1 )
			{
				log( "No axe for the web at " + ox + "," + oy + " - stopping." );
				return 60000;
			}

			useItemOnWallObject( axe, ox, oy );
		}

		actionTime = System.currentTimeMillis() + 2500L;
		return random( 1800, 2400 );
	}

	/** Walk a route to a gate object and open it; the server moves you across. */
	private int toGate( int[][] route, boolean forward, int gx, int gy )
	{
		if ( ! arrived( route, forward ) )
		{
			return walk( route, forward );
		}

		/* Entering the pen is the one place the runner looks before it leaps:
		   no dragon near the first stretch inside. */
		if ( gx == 140 && gy == 180 && forward && ! warded() && dragonNear( PEN, 0, 5, 6 ) )
		{
			return waitFor( "a dragon by the pen gate" );
		}

		if ( threatened( gx, gy ) )
		{
			return random( 1500, 2500 );
		}

		atObject( gx, gy );
		actionTime = System.currentTimeMillis() + 2500L;
		resetLeg();
		return random( 1800, 2400 );
	}

	private int pull( int lx, int ly )
	{
		log( "Pulling the lever at " + lx + "," + ly + "." );
		atObject( lx, ly );
		actionTime = System.currentTimeMillis() + 3500L;
		resetLeg();
		return random( 2500, 3500 );
	}

	/**
	 * Paralyze Monster on in a fight or in the pen, off everywhere else.
	 * Returns a wait when it changed something, 0 when nothing needed doing.
	 */
	private int prayer()
	{
		boolean want = getLevel( PRAYER ) >= PARALYZE_LEVEL && getCurrentLevel( PRAYER ) > 0
			&& ( inCombat() || inPen() );
		boolean on = isPrayerEnabled( PARALYZE_MONSTER );

		if ( want && ! on )
		{
			enablePrayer( PARALYZE_MONSTER );
			log( "Paralyze Monster on (" + ( inCombat() ? "fight" : "pen" ) + "), prayer "
				+ getCurrentLevel( PRAYER ) + "/" + getLevel( PRAYER ) + "." );
			return random( 400, 700 );
		}

		if ( ! want && on && ! inCombat() )
		{
			disablePrayer( PARALYZE_MONSTER );
			log( "Paralyze Monster off, prayer " + getCurrentLevel( PRAYER ) + "/" + getLevel( PRAYER ) + "." );
			return random( 400, 700 );
		}

		return 0;
	}

	/*
	 * Avoidance is for a runner that can be hurt. With Paralyze Monster to
	 * hand and the points to keep it up, waiting for a monster to wander off
	 * the path is all cost: the first trip made with the prayer
	 * spent eight minutes watching one zombie in the wilderness. The reserve
	 * is there so a runner whose points are nearly gone goes back to looking
	 * before it walks.
	 */
	private static final int WARD_RESERVE = 10;

	private boolean warded()
	{
		return getLevel( PRAYER ) >= PARALYZE_LEVEL && getCurrentLevel( PRAYER ) >= WARD_RESERVE;
	}

	/** Prayer worth topping up before the lever? Only for a runner that uses it. */
	private boolean wantsRecharge()
	{
		return getLevel( PRAYER ) >= PARALYZE_LEVEL && getCurrentLevel( PRAYER ) < getLevel( PRAYER )
			&& rechargeTries < 3;
	}

	private int toLever()
	{
		if ( wantsRecharge() )
		{
			if ( distanceTo( PRAY_ALTAR_X + 1, PRAY_ALTAR_Y ) > 2 )
			{
				return walk( TO_PRAY_ALTAR, true );
			}

			rechargeTries++;
			atObject( PRAY_ALTAR_X, PRAY_ALTAR_Y );   // Recharge at
			resetLeg();
			actionTime = System.currentTimeMillis() + 2500L;
			return random( 2500, 3000 );
		}

		if ( ! arrived( ARDY, true ) )
		{
			return walk( ARDY, true );
		}

		if ( getInventoryIndex( SHIELD ) != -1 && ! isItemEquipped( getInventoryIndex( SHIELD ) ) )
		{
			wearItem( getInventoryIndex( SHIELD ) );
			return random( 1000, 1500 );
		}

		return pull( 621, 596 );
	}

	/* ------------------------------------------------------------ the altar -- */

	private int toAltar()
	{
		if ( ! arrived( PEN, true ) )
		{
			return walk( PEN, true );
		}

		if ( threatened( ALTAR_X, ALTAR_Y ) )
		{
			return random( 1500, 2500 );
		}

		bindStart = getInventoryCount( PURE_ESSENCE );
		useItemOnObject( TALISMAN, ALTAR_X, ALTAR_Y );
		actionTime = System.currentTimeMillis() + 3000L;
		return random( 1500, 2000 );
	}

	/* ------------------------------------------------------------- the bank -- */

	/** Walk to a bank at one end of a route and open it; bankAtEnd says which end. */
	private int toBank( int[][] route, boolean bankAtEnd, int bankX, int bankY )
	{
		int[] banker = getNpcByIdNotTalk( BANKERS );

		if ( banker[0] != -1 && distanceTo( banker[1], banker[2] ) <= 4 && distanceTo( bankX, bankY ) <= 8 )
		{
			talkToNpc( banker[0] );
			actionTime = System.currentTimeMillis() + 3000L;
			return random( 3000, 4000 );
		}

		if ( distanceTo( bankX, bankY ) <= 2 )
		{
			return random( 1000, 1500 );   // bankers pace; wait for one
		}

		return walk( route, bankAtEnd );
	}

	/**
	 * One bank action per call. Everything that is not the kit goes in, then
	 * the kit comes out, then a sleep if one is due, then the essence. The kit
	 * is the rune axe, the talisman, the shield, three gnome meals and
	 * nothing else, which is what keeps the shield on a death.
	 */
	private int bankStep()
	{
		rechargeTries = 0;

		for ( int i = 0; i < getInventoryCount(); i++ )
		{
			int id = getInventoryId( i );

			if ( id == RUNE_AXE || id == TALISMAN || id == SHIELD || id == PURE_ESSENCE || isFood( id ) )
			{
				continue;
			}

			if ( id == SLEEPING_BAG && getFatigue() >= SLEEP_AT )
			{
				continue;   // about to use it
			}

			if ( id == BLOOD_RUNE )
			{
				trips++;
				bound += getInventoryCount( BLOOD_RUNE );
			}

			deposit( id, getInventoryCount( id ) );
			return random( 1000, 1500 );
		}

		int need = need();

		if ( need != 0 )
		{
			if ( need < 0 )
			{
				log( "The bank has no " + name( -need ) + " - stopping." );
				return 60000;
			}

			withdraw( need, 1 );
			return random( 1000, 1500 );
		}

		int food = getInventoryCount( FOOD );

		if ( food > FOOD_CARRIED )
		{
			deposit( foodCarried(), food - FOOD_CARRIED );
			return random( 1000, 1500 );
		}

		int id = food < FOOD_CARRIED ? foodInBank() : -1;

		if ( id != -1 )
		{
			withdraw( id, Math.min( FOOD_CARRIED - food, bankCount( id ) ) );
			return random( 1000, 1500 );
		}

		/* Food is the backup for avoidance. With Paralyze Monster nothing in
		   the pen or on the way can land a hit while the prayer is up, so a
		   runner that has it goes without; one that does not, stops. */
		if ( food == 0 && getLevel( PRAYER ) < PARALYZE_LEVEL )
		{
			log( "Out of gnome food in the bank - stopping." );
			return 60000;
		}

		if ( food == 0 && ! foodlessNoted )
		{
			foodlessNoted = true;
			log( "No gnome food in the bank - going without, on Paralyze Monster." );
		}

		if ( getFatigue() >= SLEEP_AT )
		{
			if ( getInventoryCount( SLEEPING_BAG ) < 1 )
			{
				if ( bankCount( SLEEPING_BAG ) < 1 )
				{
					log( "Fatigue " + getFatigue() + " and no sleeping bag in the bank - stopping." );
					return 60000;
				}

				withdraw( SLEEPING_BAG, 1 );
				return random( 1000, 1500 );
			}

			closeBank();
			return random( 800, 1200 );   // main() sees the bag and the fatigue
		}

		int room = PACK_SLOTS - getInventoryCount();

		if ( room > 0 )
		{
			if ( bankCount( PURE_ESSENCE ) < 1 )
			{
				if ( getInventoryCount( PURE_ESSENCE ) == 0 )
				{
					log( "The bank is out of pure essence - stopping." );
					return 60000;
				}
			}
			else
			{
				withdraw( PURE_ESSENCE, Math.min( room, bankCount( PURE_ESSENCE ) ) );
				return random( 1500, 2000 );
			}
		}

		if ( ! keepsShield() )
		{
			log( "Something besides the kit is worth over 20 - the shield would not be kept. Stopping." );
			return 60000;
		}

		long minutes = Math.max( 1L, ( System.currentTimeMillis() - started ) / 60000L );
		log( "Trip " + ( trips + 1 ) + " leaving: " + bound + " blood this session (" + ( bound * 60L / minutes )
			+ "/hr), " + bankCount( PURE_ESSENCE ) + " essence and " + bankCount( BLOOD_RUNE )
			+ " blood in the bank, " + deaths + " deaths." );
		refused = false;
		closeBank();
		resetLeg();
		return random( 1000, 1500 );
	}

	/** The next kit item to withdraw, 0 when the kit is whole, -id if the bank has none. */
	private int need()
	{
		int[] kit = { TALISMAN, RUNE_AXE, SHIELD };

		for ( int id : kit )
		{
			if ( getInventoryCount( id ) < 1 )
			{
				return bankCount( id ) > 0 ? id : -id;
			}
		}

		return 0;
	}

	/**
	 * Is the shield one of the three a death keeps? The server sorts the
	 * unstacked items by base price and keeps the top three; the shield is
	 * 20, so at most two other carried items may be worth more.
	 */
	private boolean keepsShield()
	{
		int above = 0;

		for ( int i = 0; i < getInventoryCount(); i++ )
		{
			ItemDef def = EntityHandler.getItemDef( getInventoryId( i ) );

			if ( def != null && ! def.isStackable() && def.getBasePrice() > 20 )
			{
				above++;
			}
		}

		return above <= 2;
	}

	private boolean isFood( int id )
	{
		for ( int f : FOOD )
		{
			if ( f == id )
			{
				return true;
			}
		}

		return false;
	}

	private int foodCarried()
	{
		for ( int f : FOOD )
		{
			if ( getInventoryCount( f ) > 0 )
			{
				return f;
			}
		}

		return -1;
	}

	private int foodInBank()
	{
		for ( int f : FOOD )
		{
			if ( bankCount( f ) > 0 )
			{
				return f;
			}
		}

		return -1;
	}

	private static String name( int id )
	{
		ItemDef def = EntityHandler.getItemDef( id );
		return def == null ? "item " + id : def.getName();
	}

	/* ---------------------------------------------------------- the danger -- */

	private static boolean dangerous( int npcId )
	{
		for ( int d : DANGER )
		{
			if ( d == npcId )
			{
				return true;
			}
		}

		return false;
	}

	/** How close a monster may be to where the runner is about to go. */
	private static int reach( int npcId )
	{
		return npcId == RED_DRAGON ? 5 : 3;
	}

	/**
	 * Is there a monster too close to (x,y), or to the runner itself? Backs
	 * off from one that is within two tiles of the runner; otherwise true
	 * means wait here.
	 */
	private boolean threatened( int x, int y )
	{
		if ( warded() )
		{
			waitingSince = 0;
			return false;   // nothing can land a hit; walk on and let prayer() handle a fight
		}

		int closest = -1, closestD = Integer.MAX_VALUE;

		for ( int i = 0; i < countNpcs(); i++ )
		{
			int id = getNpcId( i );

			if ( ! dangerous( id ) )
			{
				continue;
			}

			int nx = getNpcX( i ), ny = getNpcY( i );
			int me = Math.max( Math.abs( nx - getX() ), Math.abs( ny - getY() ) );

			if ( me < closestD )
			{
				closestD = me;
				closest = i;
			}

			if ( Math.max( Math.abs( nx - x ), Math.abs( ny - y ) ) <= reach( id ) )
			{
				if ( me <= 2 )
				{
					backOff( nx, ny );
				}
				else
				{
					waitFor( getNpcName( i ) + " near " + x + "," + y );
				}

				return true;
			}
		}

		if ( closest != -1 && closestD <= 2 )
		{
			backOff( getNpcX( closest ), getNpcY( closest ) );
			return true;
		}

		waitingSince = 0;
		return false;
	}

	/** Any dragon within r of route[from..to]? */
	private boolean dragonNear( int[][] route, int from, int to, int r )
	{
		for ( int i = 0; i < countNpcs(); i++ )
		{
			if ( getNpcId( i ) != RED_DRAGON )
			{
				continue;
			}

			for ( int j = from; j <= to && j < route.length; j++ )
			{
				if ( Math.max( Math.abs( getNpcX( i ) - route[j][0] ), Math.abs( getNpcY( i ) - route[j][1] ) ) <= r )
				{
					return true;
				}
			}
		}

		return false;
	}

	private int waitFor( String what )
	{
		long now = System.currentTimeMillis();

		if ( waitingSince == 0 || ! what.equals( lastWaitOn ) )
		{
			waitingSince = now;
			lastWaitOn = what;
			waits++;
		}

		if ( now >= waitLogTime )
		{
			waitLogTime = now + 30000L;
			log( "Waiting: " + what + " (" + ( ( now - waitingSince ) / 1000L ) + "s)." );
		}

		return random( 1500, 2500 );
	}

	/** Step a few tiles directly away from a monster, if the ground allows. */
	private void backOff( int nx, int ny )
	{
		int dx = Integer.signum( getX() - nx ), dy = Integer.signum( getY() - ny );

		if ( dx == 0 && dy == 0 )
		{
			dx = 1;
		}

		for ( int step = 5; step >= 2; step-- )
		{
			int tx = getX() + dx * step, ty = getY() + dy * step;

			if ( isReachable( tx, ty ) )
			{
				log( "Backing off from a monster at " + nx + "," + ny + " to " + tx + "," + ty + "." );
				walkTo( tx, ty );
				return;
			}
		}

		/* Nowhere straight away from it: back along the route instead. */
		if ( legRoute != null && legIndex >= 0 )
		{
			int back = Math.max( 0, Math.min( legRoute.length - 1, legIndex + ( legForward ? -2 : 2 ) ) );
			walkTo( legRoute[back][0], legRoute[back][1] );
		}
	}

	/** Caught: eat when low, otherwise keep running away from it. */
	private int flee()
	{
		if ( getCurrentLevel( HITS ) <= getLevel( HITS ) / 2 && getInventoryCount( FOOD ) > 0 )
		{
			return eat();
		}

		int[] npc = nearestDanger();

		if ( npc != null )
		{
			backOff( npc[0], npc[1] );
		}
		else
		{
			walkTo( getX(), getY() );   // clicking your own tile is the retreat
		}

		return random( 600, 900 );
	}

	private int[] nearestDanger()
	{
		int[] best = null;
		int bestD = Integer.MAX_VALUE;

		for ( int i = 0; i < countNpcs(); i++ )
		{
			if ( ! dangerous( getNpcId( i ) ) )
			{
				continue;
			}

			int d = distanceTo( getNpcX( i ), getNpcY( i ) );

			if ( d < bestD )
			{
				bestD = d;
				best = new int[] { getNpcX( i ), getNpcY( i ) };
			}
		}

		return best;
	}

	private int eat()
	{
		int slot = getInventoryIndex( FOOD );

		if ( slot != -1 )
		{
			log( "Eating at hits " + getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + "." );
			useItem( slot );
		}

		return random( 1200, 1600 );
	}

	/* ------------------------------------------------------------- walking -- */

	private void resetLeg()
	{
		legIndex = -1;
		legRoute = null;
	}

	/** At the far end of the route, for the direction being walked? */
	private boolean arrived( int[][] route, boolean forward )
	{
		int[] end = forward ? route[route.length - 1] : route[0];
		return distanceTo( end[0], end[1] ) <= 1;
	}

	/** One step along the route, never towards a waypoint a monster is near. */
	private int walk( int[][] route, boolean forward )
	{
		if ( legRoute != route || legForward != forward || legIndex < 0 )
		{
			/* A new leg starts from the nearest waypoint the client can reach,
			   so a restart on either side of a web does not aim through it. */
			legRoute = route;
			legForward = forward;
			int best = -1;

			for ( int i = 0; i < route.length; i++ )
			{
				int[] w = route[i];

				if ( ! isReachable( w[0], w[1] ) && distanceTo( w[0], w[1] ) > 1 )
				{
					continue;
				}

				if ( best == -1 || distanceTo( w[0], w[1] ) < distanceTo( route[best][0], route[best][1] ) )
				{
					best = i;
				}
			}

			legIndex = best == -1 ? ( forward ? 0 : route.length - 1 ) : best;
		}

		int[] w = route[legIndex];

		if ( distanceTo( w[0], w[1] ) <= 2 )
		{
			int next = legIndex + ( forward ? 1 : -1 );

			if ( next >= 0 && next < route.length )
			{
				legIndex = next;
				w = route[legIndex];
			}
		}

		if ( threatened( w[0], w[1] ) )
		{
			return random( 1500, 2500 );
		}

		walkTo( w[0], w[1] );
		return random( 1200, 1800 );
	}

	/* ------------------------------------------------------------ messages -- */

	@Override
	public void onServerMessage( String message )
	{
		if ( message.indexOf( "@" ) == 0 && message.length() > 5 )
		{
			message = message.substring( 5 );
		}

		if ( message.startsWith( "You require level" ) && ! refused )
		{
			refused = true;
			resetLeg();
			log( "The altar refused: runecrafting " + getLevel( RUNECRAFT ) + " - walking the essence home." );
		}

		if ( message.startsWith( "You bind the temple's power" ) )
		{
			bindStart = -1;
			resetLeg();
		}

		log( "server: " + message );
	}

	@Override
	public void paint()
	{
		drawString( "BloodRunner  trips " + trips + "  blood " + bound + "  deaths " + deaths + "  waits " + waits,
			115, 40, 1, 0xFFFFFF );
	}

	private void log( String words )
	{
		System.out.println( "[BloodRunner] " + words );
	}
}

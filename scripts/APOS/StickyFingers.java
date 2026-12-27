import org.rscdaemon.client.*;

/**
 * StickyFingers - picks the pockets of the men around Lumbridge castle, for
 * ever.
 *
 * Classic pickpocketing has no stun: a pocket either pays three coins and 8
 * thieving experience, or the man turns round and attacks. So the loop is
 * pick, and on a fight, run. A fight can't be left for three rounds, and
 * the bronze two-hander does the hitting in that time. The fight mode is
 * Controlled, so the hits that land spread the combat experience evenly over
 * attack, strength and defence.
 *
 * Death is part of the plan rather than a failure. The respawn is Lumbridge,
 * which is where the men are, so a dead thief is already back at work. Death
 * keeps the three most valuable items, and the sword and the sleeping bag are
 * the only two carried, so all a death costs is the coins in the pack.
 *
 * The sleeping bag is there because thieving tires you like any other skill,
 * and at full fatigue the pockets still pay coins but no experience.
 *
 * Coins on the ground are picked up. A man someone else killed leaves his
 * coins on top of his bones, and that is three to thirty free coins every
 * time. The bones are left.
 *
 * With "bury=N" in the parameters it also picks up the bones men leave and
 * buries them, until prayer reaches N; after that bones are left again. A
 * man always drops bones, so a thief that wins its fights feeds itself.
 * Coins still come first, being the thing someone else will take.
 *
 * Needs: a bronze two-handed sword, a sleeping bag, and to be somewhere near
 * Lumbridge castle. It never walks further than the courtyard it starts in.
 */
public final class StickyFingers extends Script
{
	private static final int HITS = 3;
	private static final int THIEVING = 17;

	private static final int[] MEN = { 11, 72, 318 };
	private static final int BRONZE_2H = 76;

	/* A real weapon handed over later wins over the two-hander: it is two
	   handed, so wielding it would pull the shield off as well. */
	private static final int[] BETTER_WEAPONS = { 93 };   // rune battle axe
	private static final int SLEEPING_BAG = 1263;
	private static final int COINS = 10;
	private static final int BONES = 20;
	private static final int PRAYER = 5;

	/** The respawn tile, in the middle of the men's wander boxes. */
	private static final int HOME_X = 122, HOME_Y = 647;

	/* The ground the men wander, with a margin. The thief never goes outside
	   it, whether it is chasing a man or a coin. */
	private static final int MIN_X = 108, MAX_X = 142, MIN_Y = 632, MAX_Y = 662;

	/** Sleep before experience stops, not at it. */
	private static final int SLEEP_AT = 95;

	private long started, pulseTime, actionTime, fightStarted;
	private int picks, fails, fights, deaths, coinsPicked;
	private int lastThieving = -1;

	/* A death sends the script no message, only a respawn with full hits.
	   Hits never climb from half to full between two ticks any other way. */
	private int lastHits = -1;
	private boolean wasFighting;
	private int farReadings;

	/* Picks clicked since the server last said anything about a pocket. A
	   pick that is answered resets it; one that is not means the server could
	   not get us to the man, whatever our own pathfinder thinks. The client
	   and server do not ship the same map, so isReachable() can call a man
	   across the courtyard's east fence reachable when the server knows the
	   fence is there. Without this the thief clicked him forever. */
	private int unanswered;

	/* Where the last unanswered man stood, and until when to leave anyone
	   there alone. Walking home is not enough on its own: from the fence the
	   bot gets a few tiles, the stranded man is still the nearest, and it
	   walks straight back to him. Shunning the spot rather than the npc is
	   deliberate -- the script API has no stable npc id, and the man tends
	   to stay pinned against the wall that stopped us anyway. */
	private int shunX = -1, shunY = -1;

	/* Where we stood for the last pick. A click that walks us somewhere is
	   being acted on, just slowly -- a man ten tiles off takes more than four
	   clicks to reach -- so only clicks made standing still count as
	   unanswered. A stall at the fence never moves us at all. Counting the
	   walking ones gave up on two far men for every walled one. */
	private int clickX = -1, clickY = -1;
	private long shunUntil;

	/** Prayer level to bury bones up to; 0 leaves bones on the floor. */
	private int buryTo;

	/* With "fight" in the parameters a fumble is fought out to the kill
	   instead of fled: a thief that out-armours the men loses nothing by it,
	   and a dead man is a pile of bones for the burying. */
	private boolean fight;
	private int buried;

	public StickyFingers( Extension ex )
	{
		super( ex );
	}

	@Override
	public void init( String params )
	{
		started = System.currentTimeMillis();

		for ( String p : ( params == null ? "" : params ).split( "[,\\s]+" ) )
		{
			if ( p.equals( "fight" ) )
			{
				fight = true;
			}

			if ( p.startsWith( "bury=" ) )
			{
				buryTo = Integer.parseInt( p.substring( 5 ) );
			}
		}

		if ( buryTo > 0 )
		{
			log( "Burying bones up to prayer " + buryTo + " (now " + getLevel( PRAYER ) + ")." );
		}

		log( "Thieving " + getLevel( THIEVING ) + ", hits " + getCurrentLevel( HITS ) + "/" + getLevel( HITS )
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
			pulseTime = System.currentTimeMillis() + 60000L;
			long minutes = Math.max( 1L, ( System.currentTimeMillis() - started ) / 60000L );
			log( "pulse " + getX() + "," + getY() + " thieving=" + getLevel( THIEVING ) + " picks=" + picks
				+ " (" + ( picks * 60L / minutes ) + "/hr) fails=" + fails + " fights=" + fights
				+ " deaths=" + deaths + " coins=" + getInventoryCount( COINS ) + " floorpicks=" + coinsPicked
				+ " hits=" + getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + " fat=" + getFatigue()
				+ ( buryTo > 0 ? " prayer=" + getLevel( PRAYER ) + " buried=" + buried : "" ) );
		}

		if ( isSleeping() )
		{
			return random( 800, 1200 );
		}

		int hits = getCurrentLevel( HITS );

		if ( lastHits != -1 && lastHits <= getLevel( HITS ) / 2 && hits == getLevel( HITS ) )
		{
			deaths++;
			wasFighting = false;
			log( "Died - death " + deaths + ", respawned at " + getX() + "," + getY() + ". Carrying on." );
		}

		lastHits = hits;

		/* A fight: click our own tile until the server lets us go. It will not
		   for the first three rounds; that click is the whole retreat. */
		if ( inCombat() )
		{
			if ( ! wasFighting )
			{
				wasFighting = true;
				fights++;
				fightStarted = System.currentTimeMillis();
			}

			if ( fight )
			{
				return random( 600, 900 );   // stand and let the fight finish
			}

			walkTo( getX(), getY() );
			return random( 500, 800 );
		}

		if ( wasFighting )
		{
			wasFighting = false;
			log( ( fight ? "Fight over after " : "Got away after " ) + ( ( System.currentTimeMillis() - fightStarted ) / 1000L ) + "s, hits "
				+ getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + "." );
		}

		if ( System.currentTimeMillis() < actionTime )
		{
			return random( 150, 300 );
		}

		if ( isQuestMenu() )
		{
			answer( 0 );
			return random( 800, 1200 );
		}

		int sword = getInventoryIndex( BRONZE_2H );

		if ( sword != -1 && ! isItemEquipped( sword ) && ! wieldingBetter() )
		{
			wearItem( sword );
			return random( 1000, 1500 );
		}

		if ( getFightMode() != 0 )
		{
			setFightMode( 0 );
			return random( 600, 900 );
		}

		if ( getFatigue() >= SLEEP_AT && getInventoryCount( SLEEPING_BAG ) > 0 )
		{
			useSleepingBag();
			actionTime = System.currentTimeMillis() + 3000L;
			return random( 2500, 3500 );
		}

		if ( inArea() || distanceTo( HOME_X, HOME_Y ) <= 40 )
		{
			farReadings = 0;
		}

		if ( ! inArea() )
		{
			if ( distanceTo( HOME_X, HOME_Y ) > 40 )
			{
				/* The client can report a nonsense position for a single tick,
				   most often around a fight or a rest. Believe it on the
				   second reading, not the first. */
				if ( ++farReadings < 2 )
				{
					return random( 1500, 2500 );
				}

				log( "At " + getX() + "," + getY() + ", too far from Lumbridge castle - not walking blind." );
				return random( 8000, 12000 );
			}

			walkTo( HOME_X, HOME_Y );
			return random( 1500, 2000 );
		}

		/* Coins on the floor beat a pocket: free, and gone if someone else
		   gets there first. */
		int[] coins = getItemById( COINS );

		if ( coins[0] != -1 && inArea( coins[1], coins[2] ) && distanceTo( coins[1], coins[2] ) <= 8
			&& isReachable( coins[1], coins[2] ) && getInventoryCount() < 30 )
		{
			coinsPicked++;
			pickupItem( COINS, coins[1], coins[2] );
			actionTime = System.currentTimeMillis() + 1200L;
			return random( 1200, 1600 );
		}

		if ( burying() )
		{
			int bones = getInventoryIndex( BONES );

			if ( bones != -1 )
			{
				buried++;
				useItem( bones );   // Bury
				actionTime = System.currentTimeMillis() + 1200L;
				return random( 1200, 1600 );
			}

			int[] pile = getItemById( BONES );

			if ( pile[0] != -1 && inArea( pile[1], pile[2] ) && distanceTo( pile[1], pile[2] ) <= 8
				&& isReachable( pile[1], pile[2] ) && getInventoryCount() < 30 )
			{
				pickupItem( BONES, pile[1], pile[2] );
				actionTime = System.currentTimeMillis() + 1200L;
				return random( 1200, 1600 );
			}
		}

		int man = nearestMan();

		if ( man == -1 )
		{
			if ( distanceTo( HOME_X, HOME_Y ) > 3 )
			{
				walkTo( HOME_X, HOME_Y );
			}

			return random( 1500, 2500 );
		}

		if ( unanswered >= 4 )
		{
			log( "No answer to " + unanswered + " picks on the man at " + getNpcX( man ) + "," + getNpcY( man )
				+ " from " + getX() + "," + getY() + " - walking home." );
			unanswered = 0;
			shunX = getNpcX( man );
			shunY = getNpcY( man );
			shunUntil = System.currentTimeMillis() + 60000L;
			walkTo( HOME_X, HOME_Y );
			actionTime = System.currentTimeMillis() + 5000L;
			return random( 1500, 2000 );
		}

		if ( getX() != clickX || getY() != clickY )
		{
			unanswered = 0;
			clickX = getX();
			clickY = getY();
		}

		unanswered++;
		thieveNpc( man );
		actionTime = System.currentTimeMillis() + 1200L;
		return random( 1300, 1700 );
	}

	/** The nearest man in the courtyard who is not already fighting someone. */
	private int nearestMan()
	{
		int best = -1, bestD = Integer.MAX_VALUE;

		for ( int i = 0; i < countNpcs(); i++ )
		{
			int id = getNpcId( i );
			boolean isMan = false;

			for ( int m : MEN )
			{
				isMan |= m == id;
			}

			if ( ! isMan || isNpcInCombat( i ) || ! inArea( getNpcX( i ), getNpcY( i ) ) )
			{
				continue;
			}

			if ( System.currentTimeMillis() < shunUntil
				&& Math.abs( getNpcX( i ) - shunX ) <= 1 && Math.abs( getNpcY( i ) - shunY ) <= 1 )
			{
				continue;
			}

			int d = distanceTo( getNpcX( i ), getNpcY( i ) );

			/* One tile away is not the same as reachable. The courtyard's east
			   fence runs between 135 and 136 at y 631-633, and a man standing
			   just the other side of it is one step off and unpickable: the
			   click goes out, the server can't path round, nothing comes back,
			   and the bot clicks him again until he wanders off. That froze
			   the thief for 18 minutes. Only our own tile is safe to take on
			   trust; everything else goes through the pathfinder. */
			if ( d < bestD && ( d == 0 || isReachable( getNpcX( i ), getNpcY( i ) ) ) )
			{
				best = i;
				bestD = d;
			}
		}

		return best;
	}

	private boolean burying()
	{
		if ( buryTo > 0 && getLevel( PRAYER ) >= buryTo )
		{
			log( "Prayer " + getLevel( PRAYER ) + " after " + buried + " bones - leaving bones from now on." );
			buryTo = 0;
		}

		return buryTo > 0;
	}

	private boolean wieldingBetter()
	{
		for ( int id : BETTER_WEAPONS )
		{
			int slot = getInventoryIndex( id );

			if ( slot != -1 && isItemEquipped( slot ) )
			{
				return true;
			}
		}

		return false;
	}

	private boolean inArea()
	{
		return inArea( getX(), getY() );
	}

	private static boolean inArea( int x, int y )
	{
		return x >= MIN_X && x <= MAX_X && y >= MIN_Y && y <= MAX_Y;
	}

	@Override
	public void onServerMessage( String message )
	{
		if ( message.indexOf( "@" ) == 0 && message.length() > 5 )
		{
			message = message.substring( 5 );
		}

		if ( message.startsWith( "You pick the" ) || message.startsWith( "You fail to pick" ) )
		{
			unanswered = 0;
		}

		if ( message.startsWith( "You pick the" ) )
		{
			picks++;
			actionTime = 0;
		}
		else if ( message.startsWith( "You fail to pick" ) )
		{
			fails++;
			actionTime = 0;
		}
		else if ( message.startsWith( "You attempt to pick" ) || message.startsWith( " You cannot retreat" )
			|| message.startsWith( "You cannot retreat" ) )
		{
			return;   // said on every pick and every fleeing tick; noise in a log
		}

		if ( getLevel( THIEVING ) != lastThieving )
		{
			if ( lastThieving != -1 )
			{
				log( "Thieving " + getLevel( THIEVING ) + "." );
			}

			lastThieving = getLevel( THIEVING );
		}

		log( "server: " + message );
	}

	@Override
	public void paint()
	{
		drawString( "StickyFingers  picks " + picks + "  fails " + fails + "  fights " + fights
			+ "  deaths " + deaths, 115, 40, 1, 0xFFFFFF );
	}

	private void log( String words )
	{
		System.out.println( "[StickyFingers] " + words );
	}
}

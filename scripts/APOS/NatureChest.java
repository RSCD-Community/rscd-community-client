import org.rscdaemon.client.*;

/**
 * NatureChest - empties the two trapped chests upstairs in the house beside
 * East Ardougne's north bank, for ever, on every world.
 *
 * The room above holds two chests side by side: the nature-rune chest (level
 * 28, a nature rune and three coins, back in 25 seconds) and the ten-coin
 * chest (level 13, back in 10). "Search for traps" is the only command used.
 * The plain "Open" sets the trap off and costs hits, and searching has no
 * failure roll, so a thief standing here can never be hurt by the chests.
 *
 * Every world runs its own copy of the room on its own timer, so the run is
 * a round: take the nature chest, hop to the next world, take that one's, and
 * so on round to the first again. By then the first has had the whole round
 * to come back. A world whose chest is still searched on arrival is the
 * oldest in the round, so it is waited on, not skipped, and the coin chest is
 * taken meanwhile. With one world there is no round and it simply waits.
 *
 * The way in is the lock door on the east side of the house, at 586,581: pick
 * the lock, step in, climb the ladder in the north-east corner. Nothing
 * aggressive comes upstairs, and a hop keeps the tile, so once the script is
 * there it stays there. It does not bank: the runes and coins stack in two
 * slots, and nothing in that room can kill the thief carrying them.
 *
 * Needs: thieving 28, a sleeping bag, and to start inside the house, upstairs,
 * or within a few steps of the lock door. It will not walk across the town.
 */
public final class NatureChest extends Script
{
	private static final int THIEVING = 17;

	private static final int NATURE_CHEST = 335, COIN_CHEST = 334;
	private static final int NATURE_X = 582, COIN_X = 584, CHEST_Y = 1527;

	private static final int NATURE_RUNE = 40;
	private static final int COINS = 10;
	private static final int SLEEPING_BAG = 1263;

	/** The lock door, a wall on the west edge of this tile; outside is this tile. */
	private static final int DOOR_X = 586, DOOR_Y = 581;
	private static final int LADDER_X = 585, LADDER_Y = 578;

	private static final int SLEEP_AT = 95;

	/* How long a world is given to send its objects before the chest tile is
	   believed. Straight after a hop nothing is drawn yet. */
	private static final long SETTLE_MS = 4000L;

	/* A hop is a fresh login, and a fresh login restarts the script from a new
	   class loader, so every field is gone on the far side of it. The session
	   totals live in system properties, the one thing the JVM keeps. */
	private static final String STARTED_KEY = "NatureChest.started";
	private static final String NATURES_KEY = "NatureChest.natures";
	private static final String HOPS_KEY = "NatureChest.hops";

	private long started, pulseTime, actionTime, settledAt;

	/* The chest comes back in 25 seconds. One not seen in this long is the
	   client's picture of the room gone stale, not the chest: after a one-tick
	   nonsense position the coin chest kept working while the nature chest
	   stayed invisible for five minutes, and a fresh login showed it at once.
	   A hop is a fresh login, so the round simply goes on. */
	private static final long CHEST_GIVE_UP_MS = 90000L;
	private int lastThieving = -1;

	/* The loot message arrives before the inventory does, so nature runes
	   are counted from the pack each tick rather than at the message. */
	private int lastNatures = -1;

	/* Straight after a hop the client can report a nonsense position for one
	   tick, while the bot is standing upstairs as ever. Believe it on the
	   second reading, not the first. */
	private int strayReadings;

	/** Nature runes taken since arriving on this world. */
	private int takenHere;

	public NatureChest( Extension ex )
	{
		super( ex );
	}

	@Override
	public void init( String params )
	{
		String was = System.getProperty( STARTED_KEY );

		if ( was == null )
		{
			started = System.currentTimeMillis();
			System.setProperty( STARTED_KEY, Long.toString( started ) );
			log( "Starting at thieving " + getLevel( THIEVING ) + "." );
		}
		else
		{
			started = Long.parseLong( was );
		}
	}

	@Override
	public int main()
	{
		if ( getInventoryCount() == 0 && getX() == 0 )
		{
			return 1000;   // not in the world yet
		}

		if ( settledAt == 0L )
		{
			settledAt = System.currentTimeMillis() + SETTLE_MS;
		}

		int natures = getInventoryCount( NATURE_RUNE );

		if ( lastNatures != -1 && natures > lastNatures )
		{
			takenHere += natures - lastNatures;
			bump( NATURES_KEY, natures - lastNatures );
		}

		lastNatures = natures;

		if ( System.currentTimeMillis() >= pulseTime )
		{
			pulseTime = System.currentTimeMillis() + 60000L;
			long minutes = Math.max( 1L, ( System.currentTimeMillis() - started ) / 60000L );
			int taken = total( NATURES_KEY );
			log( "pulse " + getX() + "," + getY() + " world=" + getWorld() + " thieving=" + getLevel( THIEVING )
				+ " nature=" + taken + " (" + ( taken * 60L / minutes ) + "/hr) hops=" + total( HOPS_KEY )
				+ " natures=" + natures + " coins=" + getInventoryCount( COINS ) + " fat=" + getFatigue() );
		}

		if ( isSleeping() )
		{
			return random( 800, 1200 );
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

		if ( getFatigue() >= SLEEP_AT && getInventoryCount( SLEEPING_BAG ) > 0 )
		{
			useSleepingBag();
			actionTime = System.currentTimeMillis() + 3000L;
			return random( 2500, 3500 );
		}

		if ( upstairs() )
		{
			strayReadings = 0;
			return chests();
		}

		if ( insideHouse() )
		{
			atObject( LADDER_X, LADDER_Y );
			actionTime = System.currentTimeMillis() + 2500L;
			return random( 2500, 3000 );
		}

		if ( getY() < 944 && distanceTo( DOOR_X, DOOR_Y ) <= 6 )
		{
			if ( getX() != DOOR_X || getY() != DOOR_Y )
			{
				walkTo( DOOR_X, DOOR_Y );
				return random( 1200, 1600 );
			}

			atWallObject2( DOOR_X, DOOR_Y );   // Pick lock
			actionTime = System.currentTimeMillis() + 2500L;
			return random( 2500, 3000 );
		}

		if ( ++strayReadings < 2 )
		{
			return random( 1500, 2500 );
		}

		log( "At " + getX() + "," + getY() + ", not at the Ardougne chest house - not walking blind." );
		return random( 8000, 12000 );
	}

	/** One action per call: this world's nature chest, then the next world. */
	private int chests()
	{
		if ( getInventoryCount() >= 30 )
		{
			log( "Pack is full - stopping." );
			return 60000;
		}

		if ( System.currentTimeMillis() < settledAt )
		{
			return random( 500, 800 );
		}

		if ( takenHere > 0 && getWorlds().length > 1 && ! inCombat() )
		{
			bump( HOPS_KEY, 1 );
			hop();
			return random( 5000, 6000 );
		}

		if ( takenHere == 0 && getWorlds().length > 1 && ! inCombat()
			&& System.currentTimeMillis() > settledAt + CHEST_GIVE_UP_MS
			&& getObjectIdFromCoords( NATURE_X, CHEST_Y ) != NATURE_CHEST )
		{
			log( "World " + getWorld() + ": no nature chest for " + ( CHEST_GIVE_UP_MS / 1000L )
				+ "s (object " + getObjectIdFromCoords( NATURE_X, CHEST_Y ) + " there) - moving on." );
			bump( HOPS_KEY, 1 );
			hop();
			return random( 5000, 6000 );
		}

		if ( getObjectIdFromCoords( NATURE_X, CHEST_Y ) == NATURE_CHEST )
		{
			atObject2( NATURE_X, CHEST_Y );
			actionTime = System.currentTimeMillis() + 3000L;
			return random( 1500, 2000 );
		}

		/* Taken here, one world, so the coin chest fills the wait. On more
		   worlds it fills the wait for a chest the round got back to early. */
		if ( takenHere > 0 )
		{
			takenHere = 0;
		}

		if ( getObjectIdFromCoords( COIN_X, CHEST_Y ) == COIN_CHEST )
		{
			atObject2( COIN_X, CHEST_Y );
			actionTime = System.currentTimeMillis() + 3000L;
			return random( 1500, 2000 );
		}

		return random( 600, 1000 );   // both searched; they come back on their own
	}

	private boolean upstairs()
	{
		return getX() >= 581 && getX() <= 585 && getY() >= 1522 && getY() <= 1527;
	}

	private boolean insideHouse()
	{
		return getX() >= 582 && getX() <= 585 && getY() >= 578 && getY() <= 583;
	}

	private static int total( String key )
	{
		return Integer.parseInt( System.getProperty( key, "0" ) );
	}

	private static void bump( String key, int by )
	{
		System.setProperty( key, Integer.toString( total( key ) + by ) );
	}

	@Override
	public void onServerMessage( String message )
	{
		if ( message.indexOf( "@" ) == 0 && message.length() > 5 )
		{
			message = message.substring( 5 );
		}

		message = message.trim();

		if ( message.startsWith( "You find treasure inside" ) )
		{
			actionTime = 0;
			return;
		}

		/* The four lines every chest says, and the banner every hop's login
		   prints: noise in a log that hops a few times a minute. */
		if ( message.startsWith( "You search the chest" ) || message.startsWith( "You find a trap" )
			|| message.startsWith( "You disable the trap" ) || message.startsWith( "You open the chest" )
			|| message.startsWith( "Welcome to" ) || message.startsWith( "This server runs" )
			|| message.startsWith( "Consider donating" ) )
		{
			return;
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
		drawString( "NatureChest  nature " + total( NATURES_KEY ) + "  hops " + total( HOPS_KEY ), 115, 40, 1,
			0xFFFFFF );
	}

	private void log( String words )
	{
		System.out.println( "[NatureChest] " + words );
	}
}

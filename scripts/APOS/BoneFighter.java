import org.rscdaemon.client.*;

/**
 * BoneFighter - kills one kind of monster where it stands and buries every
 * bone it drops, for prayer.
 *
 * Meant for a fighter whose armour already beats the target: in Classic an
 * npc can only land a hit when its attack beats about 0.85 of the player's
 * defence plus a quarter of the armour points by more than forty. Under that
 * line it can swing all day and never touch you, so this script carries no
 * food and does not flee. If a hit lands anyway, that line was wrong for this
 * character, and it says so and stops picking fights rather than guessing.
 *
 * It fights from where it was started and never wanders further than RANGE
 * tiles from that tile: it waits for a respawn rather than going looking.
 *
 * Params: the npc ids to fight, comma separated, e.g. "61" for the hill
 * giants in the Edgeville dungeon, whose big bones are 12.5 prayer apiece.
 * "until=N" stops picking fights once prayer reaches N, for a fighter that is
 * training towards something else; bones on the floor are still buried.
 */
public final class BoneFighter extends Script
{
	private static final int HITS = 3, PRAYER = 5;
	private static final int[] BONES = { 413, 20 };   // big bones first
	private static final int SLEEPING_BAG = 1263;
	private static final int SLEEP_AT = 95;
	private static final int RANGE = 12;

	private int[] targets = new int[0];
	private int homeX, homeY;
	private long started, pulseTime, actionTime;
	private int kills, buried, hitsTaken;
	private boolean fighting, hurt;
	private int lastHits = -1;
	private int untilPrayer;
	private boolean done;

	public BoneFighter( Extension ex )
	{
		super( ex );
	}

	@Override
	public void init( String params )
	{
		started = System.currentTimeMillis();
		String[] ids = ( params == null ? "" : params.trim() ).split( "[,\\s]+" );
		int n = 0;
		targets = new int[ids.length];

		for ( String id : ids )
		{
			if ( id.startsWith( "until=" ) )
			{
				untilPrayer = Integer.parseInt( id.substring( 6 ) );
			}
			else if ( id.length() > 0 )
			{
				targets[n++] = Integer.parseInt( id );
			}
		}

		targets = java.util.Arrays.copyOf( targets, n );
	}

	@Override
	public int main()
	{
		if ( getInventoryCount() == 0 && getX() == 0 )
		{
			return 1000;   // not in the world yet
		}

		if ( homeX == 0 )
		{
			homeX = getX();
			homeY = getY();
			log( "Fighting " + java.util.Arrays.toString( targets ) + " around " + homeX + "," + homeY
				+ ", hits " + getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + ", prayer " + getLevel( PRAYER ) + "." );
		}

		if ( System.currentTimeMillis() >= pulseTime )
		{
			pulseTime = System.currentTimeMillis() + 60000L;
			long minutes = Math.max( 1L, ( System.currentTimeMillis() - started ) / 60000L );
			log( "pulse " + getX() + "," + getY() + " kills=" + kills + " (" + ( kills * 60L / minutes ) + "/hr) buried="
				+ buried + " (" + ( buried * 60L / minutes ) + "/hr) prayer=" + getLevel( PRAYER ) + " hits="
				+ getCurrentLevel( HITS ) + "/" + getLevel( HITS ) + " taken=" + hitsTaken + " fat=" + getFatigue() );
		}

		if ( isSleeping() )
		{
			return random( 800, 1200 );
		}

		/* Every hit that lands is counted, and the first one is news. */
		int hits = getCurrentLevel( HITS );

		if ( lastHits != -1 && hits < lastHits )
		{
			hitsTaken++;

			if ( ! hurt )
			{
				hurt = true;
				log( "Took a hit (" + lastHits + " -> " + hits + ") - this target can hurt us, stopping." );
			}
		}

		lastHits = hits;

		if ( inCombat() )
		{
			fighting = true;
			return random( 600, 900 );   // let it finish
		}

		if ( fighting )
		{
			fighting = false;
			kills++;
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

		int slot = getInventoryIndex( BONES );

		if ( slot != -1 )
		{
			buried++;
			useItem( slot );   // Bury
			actionTime = System.currentTimeMillis() + 1200L;
			return random( 1200, 1600 );
		}

		int[] pile = getItemById( BONES );

		if ( pile[0] != -1 && nearHome( pile[1], pile[2] ) && isReachable( pile[1], pile[2] )
			&& getInventoryCount() < 30 )
		{
			pickupItem( pile[0], pile[1], pile[2] );
			actionTime = System.currentTimeMillis() + 1200L;
			return random( 1200, 1600 );
		}

		if ( untilPrayer > 0 && getLevel( PRAYER ) >= untilPrayer )
		{
			if ( ! done )
			{
				done = true;
				log( "Prayer " + getLevel( PRAYER ) + " reached after " + kills + " kills - stopping." );
			}

			return random( 5000, 8000 );
		}

		if ( hurt )
		{
			return 60000;   // a human decides what next
		}

		if ( ! nearHome( getX(), getY() ) )
		{
			walkTo( homeX, homeY );
			return random( 1500, 2000 );
		}

		int target = nearestTarget();

		if ( target != -1 )
		{
			attackNpc( target );
			actionTime = System.currentTimeMillis() + 1500L;
			return random( 1200, 1600 );
		}

		return random( 1000, 1500 );   // all dead; they come back on their own
	}

	private int nearestTarget()
	{
		int best = -1, bestD = Integer.MAX_VALUE;

		for ( int i = 0; i < countNpcs(); i++ )
		{
			int id = getNpcId( i );
			boolean wanted = false;

			for ( int t : targets )
			{
				wanted |= t == id;
			}

			int x = getNpcX( i ), y = getNpcY( i );

			if ( ! wanted || isNpcInCombat( i ) || ! nearHome( x, y ) )
			{
				continue;
			}

			int d = distanceTo( x, y );

			if ( d < bestD && ( d <= 1 || isReachable( x, y ) ) )
			{
				best = i;
				bestD = d;
			}
		}

		return best;
	}

	private boolean nearHome( int x, int y )
	{
		return Math.abs( x - homeX ) <= RANGE && Math.abs( y - homeY ) <= RANGE;
	}

	@Override
	public void onServerMessage( String message )
	{
		if ( message.indexOf( "@" ) == 0 && message.length() > 5 )
		{
			message = message.substring( 5 );
		}

		message = message.trim();

		if ( message.startsWith( "You dig a hole" ) || message.startsWith( "You bury" ) )
		{
			return;   // said on every bone; noise in a log
		}

		log( "server: " + message );
	}

	@Override
	public void paint()
	{
		drawString( "BoneFighter  kills " + kills + "  buried " + buried + "  taken " + hitsTaken, 115, 40, 1,
			0xFFFFFF );
	}

	private void log( String words )
	{
		System.out.println( "[BoneFighter] " + words );
	}
}

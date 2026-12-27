import org.rscdaemon.client.*;

/**
 * Runecrafter - spends the essence pile EssenceMiner built.
 *
 * Two altars, chosen by level: air from 1 to 14, then fire, which stands far
 * enough up the ladder (7 experience an essence against air's 5) that it is
 * the one to grind to 77. Each altar is a straight shuttle to its nearest
 * bank -- Falador west for air, Al Kharid for fire -- carrying twenty-eight
 * pure essence and coming back with a stack of runes.
 *
 * Past 77 it goes back to air. Air multiplies (eight a time at 77) where
 * blood never does, so a few thousand essence there buys the Claws of Guthix
 * stock, and it runs until the bank holds AIR_TARGET air runes. Then it
 * stops: blood is a wilderness trip and wants a kit, not this shuttle.
 *
 * The altars are a long way apart and the road between them runs through
 * the Al Kharid toll gate, so the script never makes that crossing. When the
 * level calls for the other altar it stops at the bank it is in and says
 * where to move it; the character is moved and restarted.
 *
 * Needs: pure essence in the bank, the matching talisman in the pack or the
 * bank, a sleeping bag. The pack holds the talisman, the bag and whatever
 * the bank gives it; runes are banked every trip so a death costs one load.
 *
 * It walks by zone and keeps no place in the walk: every pass it reads its
 * coordinates, finds the rectangle they fall in and clicks that rectangle's
 * target (see Zone). So it can be started, or dropped by a restart, on any
 * tile the tables cover -- inside the bank, at the altar, or halfway between
 * with a pack that is full, empty or half of each -- and the pack alone says
 * which way it goes. The tables come from tools/zones.py, which walked every
 * tile of them both ways; the handful that do not arrive are the insides of
 * houses beside the path, and there it reports where it is and stands still
 * rather than pace a wall.
 *
 * Both walks were checked against the aggressive npcs near them: the
 * Highwayman south of Falador and the Al Kharid scorpions roam boxes that
 * stop short of the path, and neither attacks above their aggression level.
 */
public final class Runecrafter extends Script
{
	private static final int RUNECRAFT = 18;
	private static final int FIRE_LEVEL = 14;
	private static final int BLOOD_LEVEL = 77;

	/** Seventy-five thousand casts of Claws of Guthix at four air each. */
	private static final int AIR_TARGET = 300000;

	private static final int PURE_ESSENCE = 1305;
	private static final int SLEEPING_BAG = 1263;
	private static final int PACK_SLOTS = 30;

	private static final int[] BANKERS = { 95, 224, 268, 485, 540, 617 };

	/** One altar and the bank that serves it. */
	private static final class Altar
	{
		final String name, bank;
		final int object, talisman, rune;
		final int altarX, altarY;
		/** Where to stand to use the talisman on the altar. */
		final int standX, standY;
		/** The bank's floor, wall to wall. First row of the walk. */
		final Zone floor;
		/** Bank first, altar last. */
		final Zone[] walk;

		Altar( String name, String bank, int object, int talisman, int rune, int altarX, int altarY,
			int standX, int standY, Zone[] walk )
		{
			this.name = name;
			this.bank = bank;
			this.object = object;
			this.talisman = talisman;
			this.rune = rune;
			this.altarX = altarX;
			this.altarY = altarY;
			this.standX = standX;
			this.standY = standY;
			this.floor = walk[0];
			this.walk = walk;
		}
	}

	private static final Altar AIR = new Altar( "air", "Falador west", 1193, 1291, 33, 307, 596, 306, 595,
		new Zone[] {
			//                              x1   y1   x2   y2    to altar   to bank
			Zone.zone( "Falador west bank", 280, 564, 286, 573,   292, 579,   284, 572 ),
			Zone.zone( "air 1",             278, 566, 299, 585,   292, 579,   284, 572 ),
			Zone.zone( "air 2",             285, 573, 304, 595,   298, 589,   292, 579 ),
			Zone.zone( "air 3",             292, 583, 312, 602,   306, 595,   298, 589 ),
		} );

	private static final Altar FIRE = new Altar( "fire", "Al Kharid", 1197, 1295, 31, 54, 649, 56, 651,
		new Zone[] {
			Zone.zone( "Al Kharid bank",    87, 689, 93, 700,     86, 691,    90, 690 ),
			Zone.zone( "fire 1",            79, 684, 97, 701,     86, 691,    90, 690 ),
			Zone.zone( "fire 2",            73, 675, 92, 697,     79, 681,    86, 691 ),
			Zone.zone( "fire 3",            65, 668, 85, 687,     71, 674,    79, 681 ),
			Zone.zone( "fire 4",            61, 659, 77, 680,     67, 665,    71, 674 ),
			Zone.zone( "fire 5",            51, 650, 73, 671,     57, 656,    67, 665 ),
			Zone.zone( "fire 6",            50, 645, 63, 662,     56, 651,    57, 656 ),
		} );

	/* Air runes in the bank as last seen through the bank window; -1 until
	   it has been opened once. Only the bank knows, so only the bank decides
	   when the air stock is finished. */
	private int airRunes = -1;

	private int trips;
	private int bound;
	private long started;
	private long pulseTime;

	/* A bind is one click and one packet; this stops it being sent twice
	   while the inventory update is still on its way. */
	private long bindTime;
	private int binding;

	public Runecrafter( Extension ex )
	{
		super( ex );
	}

	@Override
	public void init( String params )
	{
		started = System.currentTimeMillis();
		log( "Runecrafting " + getLevel( RUNECRAFT ) + ", " + altar().name + " altar." );
	}

	/** The altar this level works, or null once there is nothing left to do here. */
	private Altar altar()
	{
		int level = getLevel( RUNECRAFT );

		if ( level < FIRE_LEVEL )
		{
			return AIR;
		}

		if ( level < BLOOD_LEVEL )
		{
			return FIRE;
		}

		return airRunes >= AIR_TARGET ? null : AIR;
	}

	private static Altar other( Altar altar )
	{
		return altar == AIR ? FIRE : AIR;
	}

	@Override
	public int main()
	{
		if ( getInventoryCount() == 0 )
		{
			return 1000;   // inventory packet has not arrived yet
		}

		Altar altar = altar();

		if ( altar == null )
		{
			if ( isBanking() )
			{
				closeBank();
			}

			log( "Runecrafting " + getLevel( RUNECRAFT ) + " and " + airRunes
				+ " air runes banked - the shuttle is done. Blood is next." );
			return 60000;
		}

		if ( System.currentTimeMillis() >= pulseTime )
		{
			pulseTime = System.currentTimeMillis() + 20000L;
			log( "pulse " + getX() + "," + getY() + " inv=" + getInventoryCount()
				+ " ess=" + getInventoryCount( PURE_ESSENCE ) + " fat=" + getFatigue()
				+ " rc=" + getLevel( RUNECRAFT ) + " bank=" + isBanking() );
		}

		if ( getFatigue() > 90 )
		{
			if ( getInventoryCount( SLEEPING_BAG ) < 1 )
			{
				log( "Fatigued with no sleeping bag - stopping." );
				return 60000;
			}

			if ( ! isSleeping() )
			{
				useSleepingBag();
			}

			return random( 1000, 2000 );
		}

		if ( isBanking() )
		{
			return bankStep( altar );
		}

		if ( ! Zone.covers( altar.walk, this ) )
		{
			if ( Zone.covers( other( altar ).walk, this ) )
			{
				log( "Runecrafting " + getLevel( RUNECRAFT ) + " - " + other( altar ).name
					+ " is done. Move to " + altar.bank + " bank for the " + altar.name + " altar." );
				return 60000;
			}

			log( "Off the " + altar.name + " altar walk at " + getX() + "," + getY()
				+ " - not walking blind." );
			return random( 5000, 8000 );
		}

		if ( getInventoryCount( PURE_ESSENCE ) > 0 && getInventoryCount( altar.talisman ) > 0 )
		{
			return toAltar( altar );
		}

		return toBank( altar );
	}

	/* ---------------------------------------------------------- the altar -- */

	private int toAltar( Altar altar )
	{
		if ( distanceTo( altar.standX, altar.standY ) <= 2 )
		{
			if ( System.currentTimeMillis() < bindTime )
			{
				return random( 300, 500 );
			}

			binding = getInventoryCount( PURE_ESSENCE );
			useItemOnObject( altar.talisman, altar.altarX, altar.altarY );
			bindTime = System.currentTimeMillis() + 3000L;
			return random( 1500, 2000 );
		}

		return walk( altar, true );
	}

	/* ----------------------------------------------------------- the bank -- */

	private int toBank( Altar altar )
	{
		/* On the bank's floor first, a banker second. A banker four tiles
		   away can be four tiles away through a wall, and a character that
		   talks to one from the street stands there talking to a wall. */
		if ( ! altar.floor.holds( getX(), getY() ) )
		{
			return walk( altar, false );
		}

		int[] banker = getNpcByIdNotTalk( BANKERS );

		if ( banker[0] != -1 )
		{
			talkToNpc( banker[0] );
			return random( 3000, 4000 );
		}

		return random( 1000, 1500 );   // every banker is busy; wait for one
	}

	/**
	 * Empty the pack down to the talisman and the bag, then fill it with
	 * essence. One action per call: the bank window answers each in turn.
	 */
	private int bankStep( Altar altar )
	{
		int runes = getInventoryCount( altar.rune );

		if ( runes > 0 )
		{
			deposit( altar.rune, runes );
			return random( 1000, 1500 );
		}

		/* Anything else that is neither the talisman, the bag nor essence --
		   the other altar's talisman, a pickaxe left from mining, a rune from
		   the last altar -- goes in, so every trip carries a full load. */
		for ( int i = 0; i < getInventoryCount(); i++ )
		{
			int id = getInventoryId( i );

			if ( id != altar.talisman && id != SLEEPING_BAG && id != PURE_ESSENCE )
			{
				deposit( id, getInventoryCount( id ) );
				return random( 1000, 1500 );
			}
		}

		if ( getInventoryCount( altar.talisman ) < 1 )
		{
			if ( bankCount( altar.talisman ) < 1 )
			{
				log( "No " + altar.name + " talisman in the pack or the bank - stopping." );
				return 60000;
			}

			withdraw( altar.talisman, 1 );
			return random( 1000, 1500 );
		}

		airRunes = bankCount( AIR.rune );

		if ( altar() != altar || ! Zone.covers( altar.walk, this ) )
		{
			closeBank();
			return random( 1000, 1500 );   // main() reports the move and waits
		}

		int room = PACK_SLOTS - getInventoryCount();

		if ( room > 0 && getInventoryCount( PURE_ESSENCE ) == 0 )
		{
			if ( bankCount( PURE_ESSENCE ) < 1 )
			{
				log( "The bank is out of pure essence - stopping." );
				return 60000;
			}

			withdraw( PURE_ESSENCE, Math.min( room, bankCount( PURE_ESSENCE ) ) );
			return random( 1500, 2000 );
		}

		trips++;
		long minutes = Math.max( 1L, ( System.currentTimeMillis() - started ) / 60000L );
		log( "Trip " + trips + ": " + bound + " essence bound this session ("
			+ ( bound * 60L / minutes ) + "/hr), " + bankCount( PURE_ESSENCE )
			+ " left in the bank, runecrafting " + getLevel( RUNECRAFT ) + "." );
		closeBank();
		return random( 1000, 1500 );
	}

	/* ----------------------------------------------------------- walking -- */

	/** One pass of the walk, out to the altar or back to the bank. */
	private int walk( Altar altar, boolean out )
	{
		if ( ! Zone.walk( this, altar.walk, out ) )
		{
			log( "Walled in at " + getX() + "," + getY() + " in "
				+ Zone.at( altar.walk, getX(), getY(), out ) + " - not walking blind." );
			return random( 5000, 8000 );
		}

		return random( 1200, 1800 );
	}

	@Override
	public void onServerMessage( String message )
	{
		if ( message.indexOf( "@" ) == 0 && message.length() > 5 )
		{
			message = message.substring( 5 );
		}

		if ( message.startsWith( "You bind the temple's power" ) )
		{
			bound += binding;
			binding = 0;
			bindTime = 0;
		}

		log( "server: " + message );
	}

	@Override
	public void paint()
	{
		drawString( "Runecrafter  trips " + trips + "  bound " + bound, 115, 40, 1, 0xFFFFFF );
	}

	private void log( String words )
	{
		System.out.println( "[Runecrafter] " + words );
	}
}

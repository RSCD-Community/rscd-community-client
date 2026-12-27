import org.rscdaemon.client.*;
import java.util.Locale;

/**
 * FableMiner - the first of Fable's crew: a character who mines something,
 * stands where people walk past, and sells what it mined.
 *
 * The counter is not here. Announcing, answering, trading and refusing
 * politely are the same machine for every one of the crew, and they live in
 * MerchantScript in the client. What is left in this file is the half that
 * differs: what it sells, what it costs, and the day's work.
 *
 * The work is Varrock south-east: tin and copper until mining 15, iron from
 * there, banking at Varrock East and upgrading the pickaxe as the level
 * allows. Once the bank holds five thousand iron ore it walks to Draynor,
 * turns the lot into certificates at Giles, and carries them back as stock.
 *
 * The bank must start with the pickaxes it will grow into -- bronze through
 * rune -- and a sleeping bag. Everything else it provides for itself.
 *
 * The crew is meant to graduate: when this one's mining is high enough to be
 * worth putting on coal, a fresh character takes over the iron. That is a
 * change of rocks, ore and route, which is why those three things are kept
 * together at the top rather than scattered through the file.
 */
public final class FableMiner extends MerchantScript
{
	/* ------------------------------------------------------------- goods -- */

	/** Iron ore certificate. Five ore to Giles in Draynor makes one. */
	private static final int GOODS = 517;

	/** Coins per certificate. Shop value of the five ore inside one is 85. */
	private static final int PRICE = 500;

	/** Inventory slots in a pack. Certificates need one free unless some
	    are already carried, in which case they stack into that slot. */
	private static final int PACK_SLOTS = 30;

	public FableMiner( Extension ex )
	{
		super( ex );
	}

	@Override
	protected int[] goods()
	{
		return new int[] { GOODS };
	}

	@Override
	protected int[] goodsPer()
	{
		return new int[] { 1 };
	}

	@Override
	protected int price()
	{
		return PRICE;
	}

	@Override
	protected String goodsPlural()
	{
		return "iron ore certs";
	}

	@Override
	protected String tag()
	{
		return "FableMiner";
	}

	@Override
	protected String outOfStock()
	{
		return "Sorry m8, I'm out of stock - back once I've mined some more";
	}

	@Override
	protected boolean interested( String said )
	{
		return super.interested( said )
			|| said.indexOf( "cert" ) != -1
			|| said.indexOf( "iron" ) != -1
			|| said.indexOf( "ore" ) != -1;
	}

	@Override
	public void init( String params )
	{
		certRun   = false;
		homeRun   = false;
		exchanges = 0;
		moveTime  = -1L;
		note( "Desk open. Selling iron ore certs at " + PRICE + "gp." );
	}

	/* ------------------------------------------------------------ mining -- */

	private static final int MINING = 14;

	/** Iron needs mining 15; below that it is tin and copper. */
	private static final int IRON_LEVEL = 15;

	private static final int[] COPPER_ROCKS = { 100, 101 };
	private static final int[] TIN_ROCKS    = { 104, 105 };
	private static final int[] IRON_ROCKS   = { 102, 103 };

	private static final int COPPER_ORE = 150;
	private static final int TIN_ORE    = 202;
	private static final int IRON_ORE   = 151;

	/* Ores plus the uncut gems a swing occasionally turns up
	   (diamond 157, ruby 158, emerald 159, sapphire 160). */
	private static final int[] ORES_TO_BANK = {
		COPPER_ORE, TIN_ORE, IRON_ORE, 157, 158, 159, 160
	};

	/* Rune down to bronze, and the mining level each one demands. */
	private static final int[] PICKAXES     = { 1262, 1261, 1260, 1259, 1258, 156 };
	private static final int[] PICKAXE_REQS = {   41,   31,   21,    6,    1,   1 };

	private static final int SLEEPING_BAG = 1263;

	private static final int[] BANKERS = { 95, 224, 268, 485, 540, 617 };

	/**
	 * Iron ore in the bank that sets off a trip to Giles.
	 *
	 * Two things pull against each other here. Draynor is a long walk, and a
	 * desk that spends its day walking is a desk that mines nothing -- so the
	 * batch wants to be large. But the desk cannot sell what it has not
	 * certified, and below the threshold it stands at Varrock telling
	 * everyone it is out of stock -- so the batch wants to be small.
	 *
	 * Twenty five hundred splits it: a couple of runs a day rather than one a
	 * week, and the walk pays for itself twice, because a merchant standing
	 * in Draynor for the length of an exchange is a merchant Draynor can buy
	 * from. The trip is stock and shopfront at once.
	 */
	private static final int CERT_BATCH = 2500;

	/** Giles takes twenty-five ore at a time, and gives five certificates. */
	private static final int PER_EXCHANGE = 25;

	/*
	 * The walks. Each is a table of rectangles, and each rectangle names the
	 * tile to click heading out and the tile to click heading back (see
	 * Zone). Nothing remembers a place in a walk: the rectangle the character
	 * is standing in is the whole of what it knows, so a relogin, a death or
	 * being put down by hand anywhere these cover carries straight on.
	 *
	 * Built and proved by tools/zones.py against the server's collision grid.
	 * The first row of each is a bank floor, wall to wall.
	 *
	 * Varrock East bank to the south-east mine. The bank's only doorway is on
	 * its north side, so the walk leaves north before turning south-west, and
	 * crosses the mine's north fence through the gap west of x=79.
	 */
	private static final Zone[] MINE = {
		Zone.zone( "Varrock east bank", 98, 510, 106, 515,   95, 511,   101, 512 ),
		Zone.zone( "mine 1", 89, 503, 108, 518,   95, 511,   101, 512 ),
		Zone.zone( "mine 2", 79, 504, 101, 519,   85, 511,   95, 511 ),
		Zone.zone( "mine 3", 70, 505, 91, 527,   76, 521,   85, 511 ),
		Zone.zone( "mine 4", 68, 515, 82, 537,   74, 531,   76, 521 ),
		Zone.zone( "mine 5", 68, 525, 80, 547,   74, 541,   74, 531 ),
		Zone.zone( "mine 6", 67, 535, 80, 552,   74, 546,   74, 541 ),
	};

	/*
	 * Varrock East bank to Draynor bank: out of Varrock's west gate, down the
	 * road past the south gate, then the long run south to Draynor market.
	 * Pinned to that road rather than left to find the shortest line, because
	 * the road is known to be clear of anything that attacks a low level.
	 */
	private static final Zone[] ROAD = {
		Zone.zone( "road 1", 95, 503, 116, 518,   110, 512,   101, 512 ),
		Zone.zone( "road 2", 104, 504, 126, 518,   120, 512,   110, 512 ),
		Zone.zone( "road 3", 114, 506, 136, 518,   130, 512,   120, 512 ),
		Zone.zone( "road 4", 124, 503, 146, 518,   140, 509,   130, 512 ),
		Zone.zone( "road 5", 134, 503, 156, 516,   150, 510,   140, 509 ),
		Zone.zone( "road 6", 144, 503, 166, 517,   160, 510,   150, 510 ),
		Zone.zone( "road 7", 154, 504, 176, 517,   170, 510,   160, 510 ),
		Zone.zone( "road 8", 164, 504, 186, 518,   180, 512,   170, 510 ),
		Zone.zone( "road 9", 174, 506, 196, 518,   190, 512,   180, 512 ),
		Zone.zone( "road 10", 184, 506, 206, 518,   200, 512,   190, 512 ),
		Zone.zone( "road 11", 194, 506, 216, 518,   210, 512,   200, 512 ),
		Zone.zone( "road 12", 204, 506, 221, 523,   215, 517,   210, 512 ),
		Zone.zone( "road 13", 209, 511, 221, 533,   215, 527,   215, 517 ),
		Zone.zone( "road 14", 209, 521, 228, 540,   222, 534,   215, 527 ),
		Zone.zone( "road 15", 216, 528, 238, 540,   232, 534,   222, 534 ),
		Zone.zone( "road 16", 226, 528, 238, 550,   232, 544,   232, 534 ),
		Zone.zone( "road 17", 226, 538, 238, 560,   232, 554,   232, 544 ),
		Zone.zone( "road 18", 226, 548, 238, 570,   232, 564,   232, 554 ),
		Zone.zone( "road 19", 226, 558, 240, 580,   234, 574,   232, 564 ),
		Zone.zone( "road 20", 223, 568, 240, 590,   229, 584,   234, 574 ),
		Zone.zone( "road 21", 223, 578, 235, 600,   229, 594,   229, 584 ),
		Zone.zone( "road 22", 223, 588, 235, 610,   229, 604,   229, 594 ),
		Zone.zone( "road 23", 223, 598, 235, 620,   229, 614,   229, 604 ),
		Zone.zone( "road 24", 223, 608, 235, 630,   229, 624,   229, 614 ),
		Zone.zone( "road 25", 219, 618, 235, 638,   225, 632,   229, 624 ),
		Zone.zone( "road 26", 214, 626, 231, 642,   220, 636,   225, 632 ),
	};

	/*
	 * North-east of Draynor, where a relogin once put it with nothing in this
	 * script to explain how it got there. Walked backwards, onto the road at
	 * 229,600; the road does the rest.
	 */
	private static final Zone[] STRAY = {
		Zone.zone( "stray 1", 224, 595, 244, 615,   239, 610,   229, 600 ),
		Zone.zone( "stray 2", 234, 605, 250, 620,   245, 615,   239, 610 )
	};

	/** The two bank floors. A banker is only spoken to from one of these. */
	private static final Zone VARROCK_FLOOR = MINE[0];
	private static final Zone DRAYNOR_FLOOR =
		Zone.zone( "Draynor bank", 216, 634, 223, 638,   220, 636,   220, 636 );

	private static final int GILES     = 225;
	private static final int GILES_X   = 229;
	private static final int GILES_Y   = 632;

	/** Set at the Varrock bank when the ore pile is big enough to cert. */
	private boolean certRun;

	/**
	 * Set when Giles has nothing left to trade, and held until the mine is
	 * back in reach. Draynor alone used to decide where the script was in its
	 * cycle, which meant there was no way to be standing in Draynor and *not*
	 * be on a cert run -- the finished run fell straight back into the cert
	 * branch and re-announced itself forever. Leaving needs its own state.
	 */
	private boolean homeRun;

	/** Queued jiggle after an "I can't reach that" style message. */
	private long moveTime = -1L;

	/** Trips to Giles's counter this session, for the log. */
	private int exchanges;

	/**
	 * What it does for a living, between customers.
	 *
	 * Everything here is decided from where it is standing and what it is
	 * carrying, so a relogin in the middle of anything picks up where it left
	 * off. The one remembered thing is certRun, and losing that costs a
	 * single wasted bank trip: the next full load sees the pile again.
	 */
	@Override
	protected int work()
	{
		if ( getInventoryIndex( PICKAXES ) < 0 && ! isBanking() && ! certRun )
		{
			/* No pick and not at a bank to fetch one. Nothing to do but walk
			   back and sort it out there. */
			if ( insideBank() )
			{
				return openBank();
			}

			return walkPath( false );
		}

		if ( moveTime != -1L && System.currentTimeMillis() >= moveTime )
		{
			moveTime = -1L;
			walkTo( getX() + random( -1, 1 ), getY() + random( -1, 1 ) );
			return random( 1000, 1500 );
		}

		if ( getFatigue() > 90 )
		{
			if ( getInventoryCount( SLEEPING_BAG ) < 1 )
			{
				/* Fatigued with nothing to sleep in: the bank has the spare. */
				return insideBank() ? openBank() : walkPath( false );
			}

			if ( ! isSleeping() )
			{
				useSleepingBag();
			}

			return random( 1000, 2000 );
		}

		if ( isBanking() )
		{
			return bankStep();
		}

		if ( homeRun )
		{
			/* The road home is longer than the "lost" radius below, so this
			   flag has to survive the whole walk, not just the Draynor tiles. */
			if ( distanceTo( 86, 528 ) <= 70 )
			{
				homeRun = false;
			}
			else
			{
				return walkRoad( false );
			}
		}
		else if ( certRun || inDraynor() )
		{
			return certStep();
		}

		if ( getInventoryCount() == 30 )
		{
			return insideBank() ? openBank() : walkPath( false );
		}

		if ( insideMine() )
		{
			int[] rock;

			if ( getLevel( MINING ) >= IRON_LEVEL )
			{
				rock = getObjectById( IRON_ROCKS );
			}
			else if ( getInventoryCount( COPPER_ORE ) <= getInventoryCount( TIN_ORE ) )
			{
				rock = getObjectById( COPPER_ROCKS );
			}
			else
			{
				rock = getObjectById( TIN_ROCKS );
			}

			if ( rock[0] != -1 )
			{
				atObject( rock[1], rock[2] );
				return random( 750, 950 );
			}

			return random( 1000, 2000 );   // respawns are a few seconds
		}

		if ( distanceTo( 86, 528 ) > 70 )
		{
			/* Somewhere else entirely -- dropped in by hand, or a death. The
			   road home is the Draynor one only if it is near it. */
			if ( inDraynor() )
			{
				return certStep();
			}

			/* Standing on a road it knows is not being lost. Walking home
			   rather than onward is deliberate: it is the one direction that
			   is right whichever leg it was on, since the bank end re-decides
			   whether there is enough ore to be worth another trip. */
			if ( Zone.covers( ROAD, this ) )
			{
				return walkRoad( false );
			}

			if ( Zone.covers( STRAY, this ) )
			{
				return walk( STRAY, false );
			}

			note( "Lost at " + getX() + "," + getY() + " - not walking blind." );
			return random( 5000, 8000 );
		}

		return walkPath( true );
	}

	/* ---------------------------------------------------------- the bank -- */

	/** Walk to a banker and open the bank. */
	private int openBank()
	{
		if ( isQuestMenu() )
		{
			return leaveMenu();
		}

		/*
		 * On the bank's floor first, a banker second. Bankers can be seen
		 * from sixteen tiles off and the nearest one is very often nearest
		 * through a wall: a character that talks to it from the street asks
		 * an npc it cannot walk to, the server declines the step, and nothing
		 * moves or complains. So the only place a banker is spoken to from is
		 * inside the walls with it.
		 */
		Zone floor = inDraynor() ? DRAYNOR_FLOOR : VARROCK_FLOOR;

		if ( ! floor.holds( getX(), getY() ) )
		{
			walkTo( floor.backX, floor.backY );
			return random( 1000, 1500 );
		}

		int[] banker = getNpcByIdNotTalk( BANKERS );

		if ( banker[0] != -1 )
		{
			note( "At the bank carrying "
				+ oresCarried() + " ore, mining " + getLevel( MINING ) + "." );
			talkToNpc( banker[0] );
			return random( 3000, 4000 );
		}

		return random( 1000, 1500 );   // every banker is busy; wait for one
	}

	/**
	 * At the counter. Ore in, the right pickaxe out, and the decision about
	 * whether the pile is big enough to be worth the walk to Draynor.
	 *
	 * Certificates are never banked: they are the shop stock, and they stack
	 * into one slot, so carrying the lot costs nothing.
	 */
	private int bankStep()
	{
		if ( inDraynor() )
		{
			return certBankStep();
		}

		for ( int i = 0; i < ORES_TO_BANK.length; i++ )
		{
			int count = getInventoryCount( ORES_TO_BANK[i] );

			if ( count > 0 )
			{
				deposit( ORES_TO_BANK[i], count );
				return random( 1000, 1500 );
			}
		}

		if ( depositTakings() )
		{
			return random( 1000, 1500 );
		}

		/* Certificates belong in the pack, not in here -- stock() counts what
		   is carried, so a cert sitting in the bank is a cert the desk will
		   swear it does not have. Anything that put them in here (a hand
		   deposit, a pack that filled up mid-run) is undone on the next visit
		   rather than left to be noticed by a customer.
		
		   This has to come AFTER the ore goes in: certificates need a slot of
		   their own unless some are already carried, and a pack that just
		   walked in from the mine has none. Withdrawing first means "you
		   don't have room for that", which returns from here without changing
		   anything, so the same step runs again forever. */
		if ( bankCount( GOODS ) > 0 && ( getInventoryCount( GOODS ) > 0
			|| getInventoryCount() < PACK_SLOTS ) )
		{
			note( "Reclaiming " + bankCount( GOODS )
				+ " banked certs -- stock lives in the pack." );
			withdraw( GOODS, bankCount( GOODS ) );
			return random( 1000, 1500 );
		}

		if ( getInventoryCount( SLEEPING_BAG ) < 1 && bankCount( SLEEPING_BAG ) > 0 )
		{
			withdraw( SLEEPING_BAG, 1 );
			return random( 1000, 1500 );
		}

		/* The best pickaxe this mining level can actually swing stays in the
		   pack; every other one carried, better or worse, goes in the bank. */
		int best = -1;

		for ( int i = 0; i < PICKAXES.length; i++ )
		{
			if ( getLevel( MINING ) >= PICKAXE_REQS[i] && getInventoryCount( PICKAXES[i] ) > 0 )
			{
				best = i;
				break;
			}
		}

		if ( best == -1 )
		{
			for ( int i = 0; i < PICKAXES.length; i++ )
			{
				if ( getLevel( MINING ) >= PICKAXE_REQS[i] && bankCount( PICKAXES[i] ) > 0 )
				{
					withdraw( PICKAXES[i], 1 );
					return random( 1000, 1500 );
				}
			}
		}

		for ( int i = 0; i < PICKAXES.length; i++ )
		{
			if ( i != best && getInventoryCount( PICKAXES[i] ) > 0 )
			{
				deposit( PICKAXES[i], getInventoryCount( PICKAXES[i] ) );
				return random( 1000, 1500 );
			}
		}

		for ( int i = 0; i < best; i++ )
		{
			if ( getLevel( MINING ) >= PICKAXE_REQS[i] && bankCount( PICKAXES[i] ) > 0 )
			{
				note( "Swapping up to a better pickaxe." );
				withdraw( PICKAXES[i], 1 );
				return random( 1000, 1500 );
			}
		}

		if ( ! certRun && bankCount( IRON_ORE ) >= CERT_BATCH )
		{
			note( "" + bankCount( IRON_ORE )
				+ " iron ore banked - off to Giles." );
			certRun = true;
		}

		closeBank();
		return random( 1000, 1500 );
	}

	/* -------------------------------------------------------- the cert run -- */

	/**
	 * The Draynor end. Withdraw twenty-five ore, walk the few tiles to Giles,
	 * trade them for five certificates, repeat until the pile is gone.
	 *
	 * Twenty-five is Giles's own limit -- his menu offers five to twenty-five
	 * ores and nothing larger -- so a five thousand ore pile is two hundred
	 * of these. That is the price of certificates existing at all, and it is
	 * exactly the sort of errand a bot should be running instead of a person.
	 */
	private int certStep()
	{
		if ( ! inDraynor() )
		{
			return walkRoad( true );
		}

		if ( getInventoryCount( IRON_ORE ) >= PER_EXCHANGE )
		{
			return exchangeStep();
		}

		if ( isBanking() )
		{
			return certBankStep();
		}

		return openBank();
	}

	/** Coins. */
	private static final int COINS = 10;

	/**
	 * Bank whatever the desk has taken. True if it did.
	 *
	 * A sale needs the buyer's coins, never the desk's own, so nothing here
	 * has a use for cash in the pack -- and the pack is where a death, a
	 * disconnect mid-trade or a mistyped hand trade can lose it. Every visit
	 * to any counter empties it.
	 */
	private boolean depositTakings()
	{
		int coins = getInventoryCount( COINS );

		if ( coins < 1 )
		{
			return false;
		}

		note( "Banking " + coins + "gp of takings." );
		deposit( COINS, coins );
		return true;
	}

	/**
	 * Whether the pack is supposed to be carrying this at all.
	 *
	 * A character that arrives from Tutorial Island brings a sword, a shield,
	 * a net and a handful of runes, and nothing here ever told it to put them
	 * down. That is eight occupied slots, which is eight fewer ore -- and
	 * Giles trades twenty-five at a time, so a pack holding the starter kit
	 * can never assemble an exchange. It asks the bank for the shortfall, is
	 * told there is no room, changes nothing, and asks again. The run that
	 * turned this up had done it fifty-one thousand times.
	 *
	 * Listing what stays is safer than listing what goes: a drop, a bounty
	 * reward or a quest item nobody thought about is junk by default, and the
	 * worst that does is put something in the bank.
	 */
	private boolean keepInPack( int id )
	{
		if ( id == SLEEPING_BAG || id == GOODS || id == IRON_ORE )
		{
			return true;
		}

		for ( int i = 0; i < PICKAXES.length; i++ )
		{
			if ( PICKAXES[i] == id )
			{
				return true;
			}
		}

		return false;
	}

	/**
	 * Bank one thing the pack should not be holding. True if it did.
	 *
	 * One per call, because the bank screen is a click at a time and an
	 * unstacked item deposits as its own slot -- the stack size is read off
	 * the slot rather than assumed, so five mind-runes go in one click and a
	 * sword goes in one click.
	 */
	private boolean depositJunk()
	{
		for ( int slot = 0; slot < getInventoryCount(); slot++ )
		{
			int id = getInventoryId( slot );

			if ( id != -1 && ! keepInPack( id ) )
			{
				note( "Banking " + getItemNameId( id ) + " - the pack is for "
					+ "tools and stock." );
				deposit( id, getInventoryStack( slot ) );
				return true;
			}
		}

		return false;
	}

	/** At the Draynor counter: ore out, gems and spare ore in. */
	private int certBankStep()
	{
		for ( int i = 0; i < ORES_TO_BANK.length; i++ )
		{
			if ( ORES_TO_BANK[i] == IRON_ORE )
			{
				continue;
			}

			int count = getInventoryCount( ORES_TO_BANK[i] );

			if ( count > 0 )
			{
				deposit( ORES_TO_BANK[i], count );
				return random( 1000, 1500 );
			}
		}

		if ( depositJunk() )
		{
			return random( 1000, 1500 );
		}

		int carried = getInventoryCount( IRON_ORE );
		int room    = PACK_SLOTS - getInventoryCount();

		if ( carried < PER_EXCHANGE && bankCount( IRON_ORE ) >= PER_EXCHANGE - carried )
		{
			/*
			 * Ask for no more than there is somewhere to put. A withdraw that
			 * does not fit is refused whole -- the server says "you don't have
			 * room for that" and nothing moves -- and since nothing moves, the
			 * same step runs again on the next tick with the same numbers. That
			 * is the shape of every one of these loops: a failure that changes
			 * no state is a failure that repeats forever.
			 */
			if ( room < PER_EXCHANGE - carried )
			{
				/* What is in hand is sitting in the slots the withdraw needs.
				   Putting it back costs one click and the next pass takes the
				   whole twenty-five in a single go. */
				if ( carried > 0 )
				{
					deposit( IRON_ORE, carried );
					return random( 1000, 1500 );
				}

				note( "An empty pack still has no room for an exchange "
					+ "- ending the cert run rather than retrying." );
				certRun = false;
				homeRun = true;
				closeBank();
				return random( 1000, 1500 );
			}

			withdraw( IRON_ORE, PER_EXCHANGE - carried );
			return random( 1000, 1500 );
		}

		if ( carried < PER_EXCHANGE )
		{
			/* Less than one exchange left in the bank: put back what is in
			   hand and go home. The remainder waits for the next batch. */
			if ( carried > 0 )
			{
				deposit( IRON_ORE, carried );
				return random( 1000, 1500 );
			}

			note( "Cert run done - " + stock()
				+ " " + goodsPlural() + " in the pack." );
			certRun = false;
			homeRun = true;
			closeBank();
			return random( 1000, 1500 );
		}

		closeBank();
		return random( 1000, 1500 );
	}

	/**
	 * Back out of whatever menu is open without agreeing to anything.
	 *
	 * Giles keeps talking after a trade goes through, so the script arrives
	 * at this point with his menu still up and no ore left to sell. Clicking
	 * the first option on the way past used to answer "I have some
	 * certificates to trade in", and the two pickers behind it then took the
	 * default as well -- the run handed one certificate straight back for
	 * five ore, every single cycle, which is why a two and a half thousand
	 * ore trip finished on four hundred and ninety-nine certificates instead
	 * of five hundred. A refusal has to be chosen deliberately, never taken
	 * as whatever happens to be first.
	 */
	private int leaveMenu()
	{
		String[] options = questMenuOptions();

		for ( int i = 0; i < options.length; i++ )
		{
			String o = options[i] == null
				? "" : options[i].toLowerCase( Locale.ENGLISH );

			if ( o.indexOf( "nothing" ) != -1 || o.indexOf( "bye" ) != -1
				|| o.indexOf( "cancel" ) != -1 || o.indexOf( "no thank" ) != -1
				|| o.indexOf( "not inter" ) != -1 )
			{
				answer( i );
				return random( 1200, 1800 );
			}
		}

		/* No refusal on offer. The last option is the conventional way out of
		   an RSC menu, and it is a far better guess than the first. */
		answer( options.length - 1 );
		return random( 1200, 1800 );
	}

	/**
	 * Giles's menu, answered by what the options say rather than by counting
	 * clicks: three separate pickers in a row, and a miscount would sell the
	 * wrong ore or trade in certificates instead of ore.
	 */
	private int exchangeStep()
	{
		if ( isQuestMenu() )
		{
			String[] options = questMenuOptions();

			for ( int i = 0; i < options.length; i++ )
			{
				String o = options[i] == null ? "" : options[i].toLowerCase( Locale.ENGLISH );

				if ( o.indexOf( "ore to trade in" ) != -1 || o.equals( "iron" )
					|| o.equals( "twentyfive" ) )
				{
					if ( o.equals( "twentyfive" ) )
					{
						exchanges++;
						note( "Exchange " + exchanges
							+ ": " + PER_EXCHANGE + " ore to Giles." );
					}

					answer( i );
					return random( 1200, 1800 );
				}
			}

			/* Nothing recognised -- back out rather than click blind. */
			return leaveMenu();
		}

		int[] giles = getNpcById( GILES );

		if ( giles[0] != -1 )
		{
			talkToNpc( giles[0] );
			return random( 2000, 3000 );
		}

		walkTo( GILES_X, GILES_Y );
		return random( 1000, 1500 );
	}

	/* ------------------------------------------------------------ walking -- */

	/** Everything in the pack that came out of a rock. */
	private int oresCarried()
	{
		int total = 0;

		for ( int i = 0; i < ORES_TO_BANK.length; i++ )
		{
			total += getInventoryCount( ORES_TO_BANK[i] );
		}

		return total;
	}

	private boolean insideMine()
	{
		return ( getX() >= 66 && getX() <= 82 && getY() >= 540 && getY() <= 552 );
	}

	private boolean insideBank()
	{
		return VARROCK_FLOOR.holds( getX(), getY() );
	}

	private boolean inDraynor()
	{
		return ( getX() >= 212 && getX() <= 236 && getY() >= 624 && getY() <= 644 );
	}

	private int walkPath( boolean towardMine )
	{
		return walk( MINE, towardMine );
	}

	private int walkRoad( boolean towardDraynor )
	{
		return walk( ROAD, towardDraynor );
	}

	/** One pass of a walk: click the target of the rectangle it stands in. */
	private int walk( Zone[] table, boolean out )
	{
		if ( ! Zone.walk( this, table, out ) )
		{
			Zone here = Zone.at( table, getX(), getY(), out );
			note( ( here == null ? "Lost at " : "Walled in at " ) + getX() + "," + getY()
				+ ( here == null ? "" : " in " + here ) + " - not walking blind." );
			return random( 5000, 8000 );
		}

		return random( 1000, 1500 );
	}

	@Override
	public void onServerMessage( String message )
	{
		note( "server: " + message );

		String lower = message.toLowerCase( Locale.ENGLISH );

		if ( lower.indexOf( "standing here" ) != -1 )
		{
			/* "I can't reach that" and friends: step off the spot rather
			   than swing at the same unreachable rock for ever. */
			moveTime = System.currentTimeMillis() + random( 1500, 1800 );
		}
	}
}

import java.util.Locale;

/*
 * TPM_Shafts2Headless - feathers onto arrow shafts, the step before
 * TPM_Headless2Steel.
 *
 * Stand anywhere with arrow shafts and feathers in the pack (both stack) and
 * start it. Each use makes up to ten headless arrows. It stops by itself when
 * either stack runs out, rather than idling, so a finished run is obvious.
 *
 * The count comes from watching the headless stack grow, not from the
 * server's "You attach the feathers" line: that line doesn't say how many
 * were made, and the last batch is often fewer than ten.
 */
public class TPM_Shafts2Headless extends Script
{
	private static final int SHAFTS   = 280;
	private static final int FEATHERS = 381;
	private static final int HEADLESS = 637;

	private int   made;
	private int   lastHeadless = -1;
	private long  startTime;
	private long  moveTime;
	private int   moveX, moveY;
	private int[] initialXP;

	public TPM_Shafts2Headless( Extension e )
	{
		super( e );
	}

	public void init( String params )
	{
		System.out.println( "TPM_Shafts2Headless" );
		this.startTime = -1L;
		this.moveTime = -1L;
		this.initialXP = new int[ SKILL.length ];
	}

	public int main()
	{
		if ( this.startTime == -1L )
			this.startTime = System.currentTimeMillis();

		/* "Someone is standing here" - step off the tile and carry on. */
		if ( this.moveTime != -1L )
		{
			if ( getX() == this.moveX && getY() == this.moveY )
				walkTo( getX() + random( 0, 2 ) - random( 0, 4 ), getY() + random( 0, 2 ) - random( 0, 4 ) );
			else
				this.moveTime = -1L;

			return random( 1000, 1500 );
		}

		if ( this.initialXP[ 9 ] == 0 )
		{
			for ( int i = 0; i < SKILL.length; i++ )
				this.initialXP[ i ] = getXpForLevel( i );
			return 500;
		}

		int headless = getInventoryCount( HEADLESS );
		if ( this.lastHeadless != -1 && headless > this.lastHeadless )
			this.made += headless - this.lastHeadless;
		this.lastHeadless = headless;

		if ( getFatigue() >= 85 && ! isSleeping() )
		{
			useSleepingBag();
			return random( 1200, 2400 );
		}

		int shafts   = getInventoryIndex( SHAFTS );
		int feathers = getInventoryIndex( FEATHERS );

		if ( shafts == -1 || feathers == -1 )
		{
			System.out.println( "[TPM_Shafts2Headless] Out of " + ( shafts == -1 ? "arrow shafts" : "feathers" )
				+ " - made " + this.made + " headless arrows. Stopping." );
			stopScript();
			return 1000;
		}

		useItemWithItem( shafts, feathers );
		return random( 800, 1000 );
	}

	@Override
	public void onServerMessage( String str )
	{
		str = str.toLowerCase( Locale.ENGLISH );

		if ( str.contains( "standing" ) )
		{
			this.moveX = getX();
			this.moveY = getY();
			this.moveTime = System.currentTimeMillis();
		}
	}

	public void paint()
	{
		final int orange = 0xFFD900;
		final int white  = 0xFFFFFF;

		int x = 105;
		int y = 40;
		long secs = runSeconds();

		drawString( "TPM_Shafts2Headless", x + 10, y, 1, orange );
		y += 15;
		drawString( "Runtime: " + runtime( secs ), x + 10, y, 1, white );
		y += 15;
		drawString( "Headless: " + this.made + " - " + ( this.made * 3600L / secs ) + "/hr", x + 10, y, 1, white );
		y += 15;
		int gained = this.initialXP[ 9 ] == 0 ? 0 : getXpForLevel( 9 ) - this.initialXP[ 9 ];
		drawString( "XP: " + gained + " - " + ( gained * 3600L / secs ) + " XP/Hr", x + 10, y, 1, white );
	}

	private long runSeconds()
	{
		long secs = ( System.currentTimeMillis() - ( this.startTime > 0L ? this.startTime : System.currentTimeMillis() ) ) / 1000L;
		return secs < 1L ? 1L : secs;
	}

	private static String runtime( long secs )
	{
		if ( secs >= 3600 )
			return ( secs / 3600 ) + " hours, " + ( ( secs % 3600 ) / 60 ) + " mins, " + ( secs % 60 ) + " secs.";
		if ( secs >= 60 )
			return ( secs / 60 ) + " mins, " + ( secs % 60 ) + " secs.";
		return secs + " secs.";
	}
}

package org.rscdaemon.client;

/**
 * One rectangle of a walk, and the walk itself.
 *
 * A zone walk keeps no state. Each pass the script reads where it is, finds the
 * rectangle that holds it, and clicks that rectangle's target, which is a tile
 * inside the next rectangle along. Nothing remembers a "current waypoint", so
 * nothing is lost when a fight, a death or a restart puts the character
 * somewhere it did not plan to be: a tile inside any rectangle has an answer,
 * and the same tile always gets the same one.
 *
 * <pre>
 * private static final Zone[] TO_ALTAR = {
 *    //            x1   y1   x2   y2    out        back
 *    Zone.zone( "air 1", 280, 568, 297, 583,   292, 579,   284, 572 ),
 *    Zone.zone( "air 2", 287, 575, 302, 593,   298, 589,   292, 579 ),
 * };
 *
 * if ( ! Zone.walk( this, TO_ALTAR, packIsFull() ) ) { ...not on this walk... }
 * </pre>
 *
 * The same target is clicked on every pass until the character crosses into
 * the next rectangle. That is deliberate. A click the server never saw, or a
 * walk an npc interrupted, is put right a second later without the script
 * having to notice anything went wrong.
 *
 * Rectangles overlap, and a tile in more than one belongs to the one furthest
 * along in the direction of travel. So the character starts aiming at the next
 * target the moment it enters the next rectangle and cuts the corner the way a
 * person would, instead of walking to each target and turning on it.
 *
 * Tables are not written by hand. tools/zones.py in the server tree builds
 * them from the landscape and then walks every tile of them in both directions
 * to prove each one arrives; a table that has not been through it is a guess.
 */
public final class Zone {
   public final String name;
   public final int x1, y1, x2, y2;
   /** Where to click heading out along the table, and heading back. */
   public final int outX, outY, backX, backY;

   private Zone(String name, int x1, int y1, int x2, int y2, int outX, int outY, int backX, int backY) {
      this.name = name;
      this.x1 = Math.min(x1, x2);
      this.y1 = Math.min(y1, y2);
      this.x2 = Math.max(x1, x2);
      this.y2 = Math.max(y1, y2);
      this.outX = outX;
      this.outY = outY;
      this.backX = backX;
      this.backY = backY;
   }

   public static Zone zone(String name, int x1, int y1, int x2, int y2, int outX, int outY, int backX, int backY) {
      return new Zone(name, x1, y1, x2, y2, outX, outY, backX, backY);
   }

   public boolean holds(int x, int y) {
      return x >= this.x1 && x <= this.x2 && y >= this.y1 && y <= this.y2;
   }

   /**
    * The zone a tile belongs to, or null when it is in none of them.
    *
    * Heading out the search runs from the far end, heading back from the near
    * end, so an overlap always resolves to the zone further along.
    */
   public static Zone at(Zone[] table, int x, int y, boolean out) {
      for (int n = 0; n < table.length; n++) {
         Zone z = table[out ? table.length - 1 - n : n];

         if (z.holds(x, y)) {
            return z;
         }
      }

      return null;
   }

   /** True when the character is standing somewhere this table covers. */
   public static boolean covers(Zone[] table, Script s) {
      return at(table, s.getX(), s.getY(), true) != null;
   }

   /**
    * One pass of the walk: click the target of the zone the character is in.
    *
    * Returns false, having clicked nothing, in the two cases where walking
    * would be walking blind: the character is outside every zone, or it is
    * inside one but walled off from the way on -- a room it wandered into, the
    * wrong side of a shut gate. The script decides what either means. This
    * never clicks at a tile it cannot path to, because a character doing that
    * paces the inside of a wall until somebody notices.
    */
   public static boolean walk(Script s, Zone[] table, boolean out) {
      Zone z = at(table, s.getX(), s.getY(), out);

      if (z == null) {
         return false;
      }

      int x = out ? z.outX : z.backX;
      int y = out ? z.outY : z.backY;

      if (s.isReachable(x, y)) {
         s.walkTo(x, y);
         return true;
      }

      /* The target is in the next zone, which near the edge of the loaded
         landscape can be a tile the client has not got yet. This zone's own
         end of the path is always nearer: walk to that, the map loads on the
         way, and the next pass has the real target in reach. */
      int nearX = out ? z.backX : z.outX;
      int nearY = out ? z.backY : z.outY;

      if ((s.getX() != nearX || s.getY() != nearY) && s.isReachable(nearX, nearY)) {
         s.walkTo(nearX, nearY);
         return true;
      }

      return false;
   }

   public String toString() {
      return this.name;
   }
}

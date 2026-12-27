package org.fourz.RVNKLore.settlement;

import java.util.UUID;

/** Player facts the rules need, kept out of the rules so they can be tested. Main thread only. */
public interface PlayerChecks {

    /** Staff may run admin actions. A null actor is the console, which is staff. */
    boolean isStaff(UUID actor);

    boolean isBanned(UUID player);
}

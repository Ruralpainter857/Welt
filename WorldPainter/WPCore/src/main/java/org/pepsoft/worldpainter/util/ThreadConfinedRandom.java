package org.pepsoft.worldpainter.util;

import java.util.Random;

/**
 * A {@link Random} that produces exactly the same numbers as {@code java.util.Random} from the same seed, for use by
 * one thread at a time. It keeps its state in a plain field instead of updating an atomic one for every number drawn,
 * which is most of the cost of drawing numbers in a tight loop.
 */
public final class ThreadConfinedRandom extends Random {
    public ThreadConfinedRandom() {
        super();
    }

    public ThreadConfinedRandom(long seed) {
        super(seed);
    }

    @Override
    public void setSeed(long seed) {
        // Also called by the constructor of Random, before the fields of this class are initialised; the state therefore
        // has no initialiser that would overwrite it afterwards
        super.setSeed(seed);
        state = (seed ^ MULTIPLIER) & MASK;
    }

    @Override
    protected int next(int bits) {
        state = (state * MULTIPLIER + ADDEND) & MASK;
        return (int) (state >>> (48 - bits));
    }

    private long state;

    private static final long MULTIPLIER = 0x5DEECE66DL, ADDEND = 0xBL, MASK = (1L << 48) - 1;
    private static final long serialVersionUID = 1L;
}

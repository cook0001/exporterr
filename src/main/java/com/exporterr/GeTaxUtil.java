package com.exporterr;

import java.util.Set;

public final class GeTaxUtil
{
    public static final long MAX_TAX_PER_ITEM = 5_000_000L;

    private static final Set<Integer> EXEMPT_ITEM_IDS = Set.of(
        // Old School Bonds
        13190, 13191, 13192,
        // Low-level tools
        1755, 5325, 1785, 2347, 1733, 233, 5341, 8794, 5329, 5343, 1735, 952,
        5331, 5333, 5334, 5335, 5336, 5337, 5338, 5339, 5340,
        // Energy potions
        3008, 3010, 3012, 3014,
        // Early-game food
        365, 2309, 1891, 2140, 2142, 347, 379, 355, 2327, 351, 329, 315, 333, 361,
        // Early-game ammo & mind rune
        882, 806, 884, 807, 558, 886, 808,
        // Starter teleports
        8011, 8010, 28824, 8009, 3853, 19651, 8008, 2552, 8013, 8007
    );

    private GeTaxUtil()
    {
    }

    public static boolean isTaxExempt(int itemId)
    {
        return EXEMPT_ITEM_IDS.contains(itemId);
    }

    public static long taxPerItem(int itemId, long unitSellPrice)
    {
        if (unitSellPrice < 50L || isTaxExempt(itemId))
        {
            return 0L;
        }
        long raw = (unitSellPrice * 2L) / 100L;
        return Math.min(MAX_TAX_PER_ITEM, raw);
    }

    public static long totalTax(int itemId, long totalSaleGp, int quantity)
    {
        if (quantity <= 0 || totalSaleGp <= 0L || isTaxExempt(itemId))
        {
            return 0L;
        }
        long avgUnitPrice = totalSaleGp / quantity;
        return taxPerItem(itemId, avgUnitPrice) * (long) quantity;
    }
}

package com.exporterr;

import lombok.Value;

public interface ItemLookup
{
    @Value
    class ItemInfo
    {
        int id;
        String name;
        long wikiPrice;
        long gePrice;
        int haPrice;
        int storePrice;
        int geLimit;
        boolean members;
        boolean tradeable;
    }

    int canonicalize(int itemId);

    ItemInfo lookup(int itemId);
}

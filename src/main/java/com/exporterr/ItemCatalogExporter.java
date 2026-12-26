package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.ItemComposition;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStats;
import net.runelite.http.api.item.ItemPrice;

public class ItemCatalogExporter
{
    private final ItemManager itemManager;

    public ItemCatalogExporter(ItemManager itemManager)
    {
        this.itemManager = itemManager;
    }

    public ExportProtocol.CatalogSnapshot buildSnapshot(long nowMs)
    {
        List<ItemPrice> allPrices = itemManager.search("");
        Map<Integer, ExportProtocol.CatalogItem> byId = new HashMap<>(allPrices.size());

        for (ItemPrice price : allPrices)
        {
            int id = itemManager.canonicalize(price.getId());
            if (byId.containsKey(id))
            {
                continue;
            }
            ItemComposition comp = null;
            try
            {
                comp = itemManager.getItemComposition(id);
            }
            catch (Exception ignored)
            {
                // Cache may still be initializing on login screen; fall back to ItemPrice fields
            }
            ItemStats stats = itemManager.getItemStats(id);
            int geLimit = stats != null ? Math.max(0, stats.getGeLimit()) : 0;

            long wikiPrice = itemManager.getWikiPrice(price);
            long gePrice = price.getPrice();
            if (wikiPrice <= 0L)
            {
                wikiPrice = itemManager.getItemPriceWithSource(id, true);
            }
            if (gePrice <= 0L)
            {
                gePrice = itemManager.getItemPriceWithSource(id, false);
            }

            String name = price.getName();
            if ((name == null || name.isBlank()) && comp != null)
            {
                name = comp.getName();
            }
            if (name == null || name.isBlank() || "null".equalsIgnoreCase(name))
            {
                continue;
            }

            byId.put(id, ExportProtocol.CatalogItem.builder()
                .id(id)
                .name(name)
                .wikiPrice(Math.max(0L, wikiPrice))
                .gePrice(Math.max(0L, gePrice))
                .haPrice(comp != null ? Math.max(0, comp.getHaPrice()) : 0)
                .storePrice(comp != null ? Math.max(0, comp.getPrice()) : 0)
                .geLimit(geLimit)
                .members(comp != null && comp.isMembers())
                .tradeable(comp == null || comp.isTradeable())
                .build());
        }

        List<ExportProtocol.CatalogItem> sorted = new ArrayList<>(byId.values());
        sorted.sort(Comparator.comparing(ExportProtocol.CatalogItem::getName, String.CASE_INSENSITIVE_ORDER)
            .thenComparingInt(ExportProtocol.CatalogItem::getId));

        return ExportProtocol.CatalogSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .exportedAtMs(nowMs)
            .items(sorted)
            .build();
    }
}

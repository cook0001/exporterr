package com.exporterr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemStack;

public class LootDropTracker
{
    private static final long DEDUPE_WINDOW_MS = 2_500L;

    private final ItemLookup itemLookup;
    private final Consumer<ExportProtocol.LootDropEvent> eventSink;
    private final Map<String, Long> recentFingerprints = new LinkedHashMap<>();

    public LootDropTracker(ItemLookup itemLookup, Consumer<ExportProtocol.LootDropEvent> eventSink)
    {
        this.itemLookup = itemLookup;
        this.eventSink = eventSink;
    }

    public void recordLoot(
        String accountKey,
        String rsn,
        int world,
        String sourceName,
        int combatLevel,
        String recordType,
        int killCountAmount,
        Collection<ItemStack> stacks,
        long nowMs
    )
    {
        if (accountKey == null || accountKey.isEmpty() || stacks == null || stacks.isEmpty())
        {
            return;
        }

        Map<Integer, Long> merged = new HashMap<>();
        for (ItemStack stack : stacks)
        {
            if (stack == null || stack.getId() <= 0 || stack.getQuantity() <= 0)
            {
                continue;
            }
            int canonicalId = itemLookup.canonicalize(stack.getId());
            merged.merge(canonicalId, (long) stack.getQuantity(), Long::sum);
        }
        if (merged.isEmpty())
        {
            return;
        }

        String normalizedSource = (sourceName != null && !sourceName.isBlank())
            ? sourceName.replaceAll("<[^>]*>", "").replace('\u00A0', ' ').trim()
            : "Unknown";
        String normalizedType = (recordType != null && !recordType.isBlank()) ? recordType.toUpperCase() : "UNKNOWN";

        List<Map.Entry<Integer, Long>> sortedPairs = new ArrayList<>(merged.entrySet());
        sortedPairs.sort(Comparator.comparingInt(Map.Entry::getKey));

        String fingerprint = buildFingerprint(accountKey, normalizedType, normalizedSource, sortedPairs);
        pruneExpiredFingerprints(nowMs);
        Long previousMs = recentFingerprints.get(fingerprint);
        if (previousMs != null && (nowMs - previousMs) <= DEDUPE_WINDOW_MS)
        {
            return;
        }
        recentFingerprints.put(fingerprint, nowMs);

        List<ExportProtocol.LootItemEntry> items = new ArrayList<>(sortedPairs.size());
        long totalWiki = 0L;
        long totalGe = 0L;

        for (Map.Entry<Integer, Long> pair : sortedPairs)
        {
            int itemId = pair.getKey();
            int qty = (int) Math.min(Integer.MAX_VALUE, pair.getValue());
            long unitWiki;
            long unitGe;
            int unitHa;
            String itemName;
            if (itemId == ItemID.COINS)
            {
                itemName = "Coins";
                unitWiki = 1L;
                unitGe = 1L;
                unitHa = 0;
            }
            else if (itemId == ItemID.PLATINUM)
            {
                itemName = "Platinum token";
                unitWiki = 1000L;
                unitGe = 1000L;
                unitHa = 0;
            }
            else
            {
                ItemLookup.ItemInfo info = itemLookup.lookup(itemId);
                itemName = info != null ? info.getName() : ("Item " + itemId);
                unitWiki = info != null ? info.getWikiPrice() : 0L;
                unitGe = info != null ? info.getGePrice() : 0L;
                unitHa = info != null ? info.getHaPrice() : 0;
            }
            long effectiveWiki = unitWiki > 0L ? unitWiki : unitGe;
            long lineWiki = effectiveWiki * (long) qty;
            long lineGe = unitGe * (long) qty;
            totalWiki += lineWiki;
            totalGe += lineGe;

            items.add(ExportProtocol.LootItemEntry.builder()
                .itemId(itemId)
                .itemName(itemName)
                .quantity(qty)
                .unitWikiPrice(effectiveWiki)
                .unitGePrice(unitGe)
                .unitHaPrice(unitHa)
                .totalWikiValue(lineWiki)
                .totalGeValue(lineGe)
                .build());
        }

        ExportProtocol.LootDropEvent event = ExportProtocol.LootDropEvent.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .eventId(UUID.randomUUID().toString())
            .eventType("loot_drop")
            .timestampMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .world(world)
            .sourceName(normalizedSource)
            .combatLevel(Math.max(0, combatLevel))
            .recordType(normalizedType)
            .killCountAmount(Math.max(1, killCountAmount))
            .totalWikiValue(totalWiki)
            .totalGeValue(totalGe)
            .items(items)
            .build();

        eventSink.accept(event);
    }

    private static String buildFingerprint(
        String accountKey,
        String recordType,
        String sourceName,
        List<Map.Entry<Integer, Long>> sortedPairs
    )
    {
        StringBuilder sb = new StringBuilder();
        sb.append(accountKey).append('|').append(recordType).append('|').append(sourceName.toLowerCase());
        for (Map.Entry<Integer, Long> pair : sortedPairs)
        {
            sb.append('|').append(pair.getKey()).append(':').append(pair.getValue());
        }
        return sb.toString();
    }

    private void pruneExpiredFingerprints(long nowMs)
    {
        Iterator<Map.Entry<String, Long>> it = recentFingerprints.entrySet().iterator();
        while (it.hasNext())
        {
            if (nowMs - it.next().getValue() > DEDUPE_WINDOW_MS)
            {
                it.remove();
            }
        }
    }
}

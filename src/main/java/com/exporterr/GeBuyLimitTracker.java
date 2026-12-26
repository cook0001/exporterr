package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

public class GeBuyLimitTracker
{
    public static final long FOUR_HOURS_MS = 4L * 60L * 60L * 1000L;

    private static class LimitWindow
    {
        int itemId;
        String itemName;
        int geLimit;
        int boughtInWindow;
        long windowStartedAtMs;
        long resetsAtMs;
        long lastBuyAtMs;
    }

    private final ItemLookup itemLookup;
    private final BiConsumer<String, ExportProtocol.GeLimitsSnapshot> snapshotSink;
    private final Map<String, Map<Integer, LimitWindow>> windowsByAccount = new HashMap<>();

    public GeBuyLimitTracker(
        ItemLookup itemLookup,
        BiConsumer<String, ExportProtocol.GeLimitsSnapshot> snapshotSink
    )
    {
        this.itemLookup = itemLookup;
        this.snapshotSink = snapshotSink;
    }

    public void restoreFromSnapshot(String accountKey, ExportProtocol.GeLimitsSnapshot snapshot, long nowMs)
    {
        if (accountKey == null || accountKey.isEmpty() || snapshot == null || snapshot.getLimits() == null)
        {
            return;
        }
        Map<Integer, LimitWindow> map = windowsByAccount.computeIfAbsent(accountKey, k -> new HashMap<>());
        for (ExportProtocol.GeBuyLimitEntry entry : snapshot.getLimits())
        {
            if (entry.getResetsAtMs() <= nowMs || entry.getBoughtInWindow() <= 0)
            {
                continue;
            }
            LimitWindow existing = map.get(entry.getItemId());
            if (existing == null)
            {
                LimitWindow w = new LimitWindow();
                w.itemId = entry.getItemId();
                w.itemName = entry.getItemName();
                w.geLimit = entry.getGeLimit();
                w.boughtInWindow = entry.getBoughtInWindow();
                w.windowStartedAtMs = entry.getWindowStartedAtMs();
                w.resetsAtMs = entry.getResetsAtMs();
                w.lastBuyAtMs = entry.getLastBuyAtMs();
                map.put(w.itemId, w);
            }
            else if (entry.getWindowStartedAtMs() < existing.windowStartedAtMs && entry.getResetsAtMs() > existing.lastBuyAtMs)
            {
                existing.boughtInWindow += entry.getBoughtInWindow();
                existing.windowStartedAtMs = entry.getWindowStartedAtMs();
                existing.resetsAtMs = entry.getResetsAtMs();
            }
        }
    }

    public void recordBuyFill(
        String accountKey,
        String rsn,
        int rawItemId,
        int deltaQuantity,
        long nowMs
    )
    {
        if (accountKey == null || accountKey.isEmpty() || deltaQuantity <= 0)
        {
            return;
        }
        int itemId = itemLookup.canonicalize(rawItemId);
        ItemLookup.ItemInfo info = itemLookup.lookup(itemId);
        int geLimit = info != null ? Math.max(0, info.getGeLimit()) : 0;
        String itemName = info != null ? info.getName() : ("Item " + itemId);

        Map<Integer, LimitWindow> map = windowsByAccount.computeIfAbsent(accountKey, k -> new HashMap<>());
        pruneExpired(map, nowMs);

        LimitWindow window = map.get(itemId);
        if (window == null || nowMs >= window.resetsAtMs)
        {
            window = new LimitWindow();
            window.itemId = itemId;
            window.itemName = itemName;
            window.geLimit = geLimit;
            window.boughtInWindow = deltaQuantity;
            window.windowStartedAtMs = nowMs;
            window.resetsAtMs = nowMs + FOUR_HOURS_MS;
            window.lastBuyAtMs = nowMs;
            map.put(itemId, window);
        }
        else
        {
            window.itemName = itemName;
            if (geLimit > 0)
            {
                window.geLimit = geLimit;
            }
            window.boughtInWindow += deltaQuantity;
            window.lastBuyAtMs = nowMs;
        }

        publish(accountKey, rsn, map, nowMs);
    }

    public void pruneAndPublishIfChanged(String accountKey, String rsn, long nowMs)
    {
        if (accountKey == null || accountKey.isEmpty())
        {
            return;
        }
        Map<Integer, LimitWindow> map = windowsByAccount.get(accountKey);
        if (map == null)
        {
            return;
        }
        if (pruneExpired(map, nowMs))
        {
            publish(accountKey, rsn, map, nowMs);
        }
    }

    private static boolean pruneExpired(Map<Integer, LimitWindow> map, long nowMs)
    {
        boolean removed = false;
        Iterator<Map.Entry<Integer, LimitWindow>> it = map.entrySet().iterator();
        while (it.hasNext())
        {
            if (nowMs >= it.next().getValue().resetsAtMs)
            {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    private void publish(String accountKey, String rsn, Map<Integer, LimitWindow> map, long nowMs)
    {
        List<ExportProtocol.GeBuyLimitEntry> entries = new ArrayList<>(map.size());
        for (LimitWindow w : map.values())
        {
            int remaining = w.geLimit > 0 ? Math.max(0, w.geLimit - w.boughtInWindow) : -1;
            entries.add(ExportProtocol.GeBuyLimitEntry.builder()
                .itemId(w.itemId)
                .itemName(w.itemName)
                .geLimit(w.geLimit)
                .boughtInWindow(w.boughtInWindow)
                .remainingLimit(remaining)
                .windowStartedAtMs(w.windowStartedAtMs)
                .resetsAtMs(w.resetsAtMs)
                .lastBuyAtMs(w.lastBuyAtMs)
                .build());
        }
        entries.sort(Comparator.comparingLong(ExportProtocol.GeBuyLimitEntry::getResetsAtMs)
            .thenComparing(ExportProtocol.GeBuyLimitEntry::getItemName, String.CASE_INSENSITIVE_ORDER));

        snapshotSink.accept(accountKey, ExportProtocol.GeLimitsSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .limits(entries)
            .build());
    }
}

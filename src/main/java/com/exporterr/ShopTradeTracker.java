package com.exporterr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.runelite.api.gameval.ItemID;

public class ShopTradeTracker
{
    private static class PendingBatch
    {
        String accountKey;
        String rsn;
        int world;
        String shopName;
        String side;
        int itemId;
        String itemName;
        int quantity;
        long totalGp;
        long referenceWikiPrice;
        long referenceGePrice;
        int referenceHaPrice;
        long lastTimestampMs;
    }

    private final ItemLookup itemLookup;
    private final Consumer<ExportProtocol.TradeEvent> eventSink;

    private boolean shopOpen;
    private String currentShopName;
    private Map<Integer, Long> previousInventory = new HashMap<>();
    private PendingBatch pendingBatch;

    public ShopTradeTracker(ItemLookup itemLookup, Consumer<ExportProtocol.TradeEvent> eventSink)
    {
        this.itemLookup = itemLookup;
        this.eventSink = eventSink;
    }

    public boolean isShopOpen()
    {
        return shopOpen;
    }

    public void onShopOpened(String shopName, Map<Integer, Long> currentInventory)
    {
        flushPending();
        this.shopOpen = true;
        this.currentShopName = normalizeShopName(shopName);
        this.previousInventory = new HashMap<>(currentInventory);
    }

    public void updateShopName(String shopName)
    {
        if (shopOpen && shopName != null && !shopName.isBlank())
        {
            String normalized = normalizeShopName(shopName);
            if (!Objects.equals(this.currentShopName, normalized))
            {
                if (pendingBatch != null && "NPC Shop".equals(pendingBatch.shopName))
                {
                    pendingBatch.shopName = normalized;
                }
                this.currentShopName = normalized;
            }
        }
    }

    public void onInventoryChanged(
        String accountKey,
        String rsn,
        int world,
        Map<Integer, Long> currentInventory,
        long nowMs
    )
    {
        if (!shopOpen || accountKey == null || accountKey.isEmpty())
        {
            return;
        }

        long prevCoins = previousInventory.getOrDefault(ItemID.COINS, 0L);
        long currCoins = currentInventory.getOrDefault(ItemID.COINS, 0L);
        long coinDelta = currCoins - prevCoins;

        Set<Integer> allIds = new HashSet<>(previousInventory.keySet());
        allIds.addAll(currentInventory.keySet());
        allIds.remove(ItemID.COINS);

        List<Map.Entry<Integer, Long>> changedItems = new ArrayList<>();
        for (int id : allIds)
        {
            long delta = currentInventory.getOrDefault(id, 0L) - previousInventory.getOrDefault(id, 0L);
            if (delta != 0L)
            {
                changedItems.add(Map.entry(id, delta));
            }
        }

        previousInventory = new HashMap<>(currentInventory);

        if (coinDelta == 0L || changedItems.size() != 1)
        {
            return;
        }

        int itemId = changedItems.get(0).getKey();
        long itemDelta = changedItems.get(0).getValue();

        String side;
        int qty;
        long gp;
        if (itemDelta > 0L && coinDelta < 0L)
        {
            side = "buy";
            qty = (int) Math.min(Integer.MAX_VALUE, itemDelta);
            gp = -coinDelta;
        }
        else if (itemDelta < 0L && coinDelta > 0L)
        {
            side = "sell";
            qty = (int) Math.min(Integer.MAX_VALUE, -itemDelta);
            gp = coinDelta;
        }
        else
        {
            return;
        }

        if (pendingBatch != null
            && Objects.equals(pendingBatch.accountKey, accountKey)
            && Objects.equals(pendingBatch.shopName, currentShopName)
            && Objects.equals(pendingBatch.side, side)
            && pendingBatch.itemId == itemId)
        {
            pendingBatch.quantity += qty;
            pendingBatch.totalGp += gp;
            pendingBatch.rsn = rsn;
            pendingBatch.world = world;
            pendingBatch.lastTimestampMs = nowMs;
        }
        else
        {
            flushPending();
            ItemLookup.ItemInfo info = itemLookup.lookup(itemId);
            pendingBatch = new PendingBatch();
            pendingBatch.accountKey = accountKey;
            pendingBatch.rsn = rsn;
            pendingBatch.world = world;
            pendingBatch.shopName = currentShopName;
            pendingBatch.side = side;
            pendingBatch.itemId = itemId;
            pendingBatch.itemName = info != null ? info.getName() : ("Item " + itemId);
            pendingBatch.quantity = qty;
            pendingBatch.totalGp = gp;
            pendingBatch.referenceWikiPrice = info != null ? info.getWikiPrice() : 0L;
            pendingBatch.referenceGePrice = info != null ? info.getGePrice() : 0L;
            pendingBatch.referenceHaPrice = info != null ? info.getHaPrice() : 0;
            pendingBatch.lastTimestampMs = nowMs;
        }
    }

    public void onShopClosed()
    {
        flushPending();
        shopOpen = false;
        currentShopName = null;
        previousInventory.clear();
    }

    public void flushPending()
    {
        if (pendingBatch == null || pendingBatch.quantity <= 0 || pendingBatch.totalGp <= 0L)
        {
            pendingBatch = null;
            return;
        }

        ExportProtocol.TradeEvent event = ExportProtocol.TradeEvent.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .eventId(UUID.randomUUID().toString())
            .eventType("shop_trade")
            .timestampMs(pendingBatch.lastTimestampMs)
            .accountKey(pendingBatch.accountKey)
            .rsn(pendingBatch.rsn)
            .world(pendingBatch.world)
            .side(pendingBatch.side)
            .itemId(pendingBatch.itemId)
            .itemName(pendingBatch.itemName)
            .quantity(pendingBatch.quantity)
            .totalGp(pendingBatch.totalGp)
            .shopName(pendingBatch.shopName)
            .referenceWikiPrice(pendingBatch.referenceWikiPrice)
            .referenceGePrice(pendingBatch.referenceGePrice)
            .referenceHaPrice(pendingBatch.referenceHaPrice)
            .build();

        pendingBatch = null;
        eventSink.accept(event);
    }

    public static String normalizeShopName(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return "NPC Shop";
        }
        String cleaned = raw.replaceAll("<[^>]*>", "").replace('\u00A0', ' ').trim();
        return cleaned.isEmpty() ? "NPC Shop" : cleaned;
    }
}

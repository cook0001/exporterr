package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.runelite.api.GrandExchangeOfferState;

public class GeOfferTracker
{
    @FunctionalInterface
    public interface BuyFillListener
    {
        void onBuyFill(String accountKey, String rsn, int itemId, int deltaQuantity, long nowMs);
    }

    private static class SlotState
    {
        String offerId;
        int slot;
        String accountKey;
        String rsn;
        String side;
        int itemId;
        String itemName;
        int totalQuantity;
        int filledQuantity;
        long offerUnitPrice;
        long totalGp;
        long accumulatedGeTax;
        String status;
        boolean baselineOnly;
        long referenceWikiPrice;
        long referenceGePrice;
        int referenceHaPrice;
        long startedAtMs;
        long updatedAtMs;

        boolean matchesSameOffer(int itemId, String side, int totalQuantity, long offerUnitPrice, int filledQuantity, long totalGp)
        {
            return this.itemId == itemId
                && this.side.equals(side)
                && this.totalQuantity == totalQuantity
                && this.offerUnitPrice == offerUnitPrice
                && filledQuantity >= this.filledQuantity
                && totalGp >= this.totalGp;
        }

        boolean hasIdenticalSnapshot(int itemId, String side, int totalQuantity, long offerUnitPrice, int filledQuantity, long totalGp, String status)
        {
            return this.itemId == itemId
                && this.side.equals(side)
                && this.totalQuantity == totalQuantity
                && this.offerUnitPrice == offerUnitPrice
                && this.filledQuantity == filledQuantity
                && this.totalGp == totalGp
                && this.status.equals(status);
        }
    }

    private final ItemLookup itemLookup;
    private final Consumer<ExportProtocol.TradeEvent> eventSink;
    private final Consumer<ExportProtocol.ActiveOffersSnapshot> activeOffersSink;
    private final Consumer<ExportProtocol.GeSlotStateSnapshot> slotStateSink;
    private final BuyFillListener buyFillListener;
    private final Map<String, Map<Integer, SlotState>> slotsByAccount = new HashMap<>();

    public GeOfferTracker(
        ItemLookup itemLookup,
        Consumer<ExportProtocol.TradeEvent> eventSink,
        Consumer<ExportProtocol.ActiveOffersSnapshot> activeOffersSink,
        Consumer<ExportProtocol.GeSlotStateSnapshot> slotStateSink
    )
    {
        this(itemLookup, eventSink, activeOffersSink, slotStateSink, null);
    }

    public GeOfferTracker(
        ItemLookup itemLookup,
        Consumer<ExportProtocol.TradeEvent> eventSink,
        Consumer<ExportProtocol.ActiveOffersSnapshot> activeOffersSink,
        Consumer<ExportProtocol.GeSlotStateSnapshot> slotStateSink,
        BuyFillListener buyFillListener
    )
    {
        this.itemLookup = itemLookup;
        this.eventSink = eventSink;
        this.activeOffersSink = activeOffersSink;
        this.slotStateSink = slotStateSink;
        this.buyFillListener = buyFillListener;
    }

    public void restoreFromSlotStateSnapshot(ExportProtocol.GeSlotStateSnapshot snapshot)
    {
        if (snapshot == null || snapshot.getSlots() == null)
        {
            return;
        }
        for (ExportProtocol.PersistedGeSlot p : snapshot.getSlots())
        {
            if (p.getAccountKey() == null || p.getOfferId() == null || p.getSide() == null || p.getStatus() == null)
            {
                continue;
            }
            SlotState state = new SlotState();
            state.offerId = p.getOfferId();
            state.slot = p.getSlot();
            state.accountKey = p.getAccountKey();
            state.rsn = p.getRsn();
            state.side = p.getSide();
            state.itemId = p.getItemId();
            state.itemName = p.getItemName();
            state.totalQuantity = p.getTotalQuantity();
            state.filledQuantity = p.getFilledQuantity();
            state.offerUnitPrice = p.getOfferUnitPrice();
            state.totalGp = p.getTotalGp();
            state.accumulatedGeTax = p.getAccumulatedGeTax();
            state.status = p.getStatus();
            state.baselineOnly = p.isBaselineOnly();
            state.referenceWikiPrice = p.getReferenceWikiPrice();
            state.referenceGePrice = p.getReferenceGePrice();
            state.referenceHaPrice = p.getReferenceHaPrice();
            state.startedAtMs = p.getStartedAtMs();
            state.updatedAtMs = p.getUpdatedAtMs();

            slotsByAccount
                .computeIfAbsent(p.getAccountKey(), k -> new HashMap<>())
                .putIfAbsent(p.getSlot(), state);
        }
    }

    public void restoreFromActiveOffersSnapshot(ExportProtocol.ActiveOffersSnapshot snapshot)
    {
        if (snapshot == null || snapshot.getOffers() == null)
        {
            return;
        }
        for (ExportProtocol.ActiveGeOffer offer : snapshot.getOffers())
        {
            if (offer.getAccountKey() == null || offer.getOfferId() == null)
            {
                continue;
            }
            Map<Integer, SlotState> acct = slotsByAccount.computeIfAbsent(offer.getAccountKey(), k -> new HashMap<>());
            if (acct.containsKey(offer.getSlot()))
            {
                continue;
            }
            SlotState state = new SlotState();
            state.offerId = offer.getOfferId();
            state.slot = offer.getSlot();
            state.accountKey = offer.getAccountKey();
            state.rsn = offer.getRsn();
            state.side = offer.getSide();
            state.itemId = offer.getItemId();
            state.itemName = offer.getItemName();
            state.totalQuantity = offer.getTotalQuantity();
            state.filledQuantity = offer.getFilledQuantity();
            state.offerUnitPrice = offer.getOfferUnitPrice();
            state.totalGp = offer.getTotalGp();
            state.accumulatedGeTax = "sell".equals(offer.getSide())
                ? GeTaxUtil.totalTax(offer.getItemId(), offer.getTotalGp(), offer.getFilledQuantity())
                : 0L;
            state.status = "active";
            state.baselineOnly = false;
            state.referenceWikiPrice = offer.getReferenceWikiPrice();
            state.referenceGePrice = offer.getReferenceGePrice();
            state.referenceHaPrice = offer.getReferenceHaPrice();
            state.startedAtMs = offer.getStartedAtMs();
            state.updatedAtMs = offer.getUpdatedAtMs();
            acct.put(offer.getSlot(), state);
        }
    }

    public void onOfferChanged(
        String accountKey,
        String rsn,
        int world,
        int slot,
        GrandExchangeOfferState offerState,
        int rawItemId,
        int totalQuantity,
        int quantitySold,
        long offerUnitPrice,
        long spent,
        boolean loginSync,
        long nowMs
    )
    {
        if (accountKey == null || accountKey.isEmpty() || offerState == null)
        {
            return;
        }

        Map<Integer, SlotState> accountSlots = slotsByAccount.computeIfAbsent(accountKey, k -> new HashMap<>());

        if (offerState == GrandExchangeOfferState.EMPTY)
        {
            SlotState removed = accountSlots.remove(slot);
            if (removed != null)
            {
                publishSnapshots(accountKey, rsn, nowMs);
            }
            return;
        }

        String side = resolveSide(offerState);
        String status = resolveStatus(offerState);
        if (side == null || status == null)
        {
            return;
        }

        int itemId = itemLookup.canonicalize(rawItemId);
        SlotState existing = accountSlots.get(slot);

        if (existing != null && existing.hasIdenticalSnapshot(itemId, side, totalQuantity, offerUnitPrice, quantitySold, spent, status))
        {
            existing.rsn = rsn;
            return;
        }

        if (loginSync && existing != null && !"active".equals(existing.status) && "active".equals(status)
            && existing.matchesSameOffer(itemId, side, totalQuantity, offerUnitPrice, quantitySold, spent))
        {
            return;
        }

        ItemLookup.ItemInfo info = itemLookup.lookup(itemId);
        SlotState current;
        boolean shouldEmitTrade = false;
        int liveBuyDelta = 0;

        if (existing != null && existing.matchesSameOffer(itemId, side, totalQuantity, offerUnitPrice, quantitySold, spent))
        {
            int deltaQty = quantitySold - existing.filledQuantity;
            long deltaGp = spent - existing.totalGp;
            boolean statusChanged = !status.equals(existing.status);

            current = existing;
            current.rsn = rsn;
            current.filledQuantity = quantitySold;
            current.totalGp = spent;
            current.status = status;
            current.updatedAtMs = nowMs;
            if (info != null)
            {
                current.itemName = info.getName();
                current.referenceWikiPrice = info.getWikiPrice();
                current.referenceGePrice = info.getGePrice();
                current.referenceHaPrice = info.getHaPrice();
            }

            if (deltaQty > 0 && "sell".equals(current.side))
            {
                current.accumulatedGeTax += GeTaxUtil.totalTax(current.itemId, deltaGp, deltaQty);
            }
            if (deltaQty > 0 && "buy".equals(current.side))
            {
                liveBuyDelta = deltaQty;
            }

            if (current.baselineOnly)
            {
                if (deltaQty > 0)
                {
                    current.baselineOnly = false;
                    shouldEmitTrade = true;
                }
            }
            else if ((deltaQty > 0 || statusChanged) && current.filledQuantity > 0)
            {
                shouldEmitTrade = true;
            }
        }
        else
        {
            current = new SlotState();
            current.offerId = "ge:" + accountKey + ":" + slot + ":" + nowMs + ":" + itemId + ":" + side;
            current.slot = slot;
            current.accountKey = accountKey;
            current.rsn = rsn;
            current.side = side;
            current.itemId = itemId;
            current.itemName = info != null ? info.getName() : ("Item " + itemId);
            current.totalQuantity = totalQuantity;
            current.filledQuantity = quantitySold;
            current.offerUnitPrice = offerUnitPrice;
            current.totalGp = spent;
            current.accumulatedGeTax = ("sell".equals(side) && quantitySold > 0)
                ? GeTaxUtil.totalTax(itemId, spent, quantitySold)
                : 0L;
            current.status = status;
            current.baselineOnly = loginSync && (quantitySold > 0 || !"active".equals(status));
            current.referenceWikiPrice = info != null ? info.getWikiPrice() : 0L;
            current.referenceGePrice = info != null ? info.getGePrice() : 0L;
            current.referenceHaPrice = info != null ? info.getHaPrice() : 0;
            current.startedAtMs = nowMs;
            current.updatedAtMs = nowMs;
            accountSlots.put(slot, current);

            if (!current.baselineOnly && current.filledQuantity > 0)
            {
                shouldEmitTrade = true;
                if ("buy".equals(current.side))
                {
                    liveBuyDelta = current.filledQuantity;
                }
            }
        }

        if (liveBuyDelta > 0 && buyFillListener != null)
        {
            buyFillListener.onBuyFill(accountKey, rsn, current.itemId, liveBuyDelta, nowMs);
        }

        if (shouldEmitTrade)
        {
            ExportProtocol.TradeEvent event = ExportProtocol.TradeEvent.builder()
                .schemaVersion(ExportProtocol.SCHEMA_VERSION)
                .eventId(UUID.randomUUID().toString())
                .eventType("ge_offer_upsert")
                .timestampMs(nowMs)
                .accountKey(accountKey)
                .rsn(rsn)
                .world(world)
                .offerId(current.offerId)
                .slot(slot)
                .status(current.status)
                .side(current.side)
                .itemId(current.itemId)
                .itemName(current.itemName)
                .totalQuantity(current.totalQuantity)
                .quantity(current.filledQuantity)
                .offerUnitPrice(current.offerUnitPrice)
                .totalGp(current.totalGp)
                .geTax(current.accumulatedGeTax)
                .referenceWikiPrice(current.referenceWikiPrice)
                .referenceGePrice(current.referenceGePrice)
                .referenceHaPrice(current.referenceHaPrice)
                .build();

            eventSink.accept(event);
        }

        publishSnapshots(accountKey, rsn, nowMs);
    }

    public void publishSnapshots(String accountKey, String rsn, long nowMs)
    {
        List<ExportProtocol.ActiveGeOffer> active = new ArrayList<>();
        List<ExportProtocol.PersistedGeSlot> persisted = new ArrayList<>();

        for (Map<Integer, SlotState> accountSlots : slotsByAccount.values())
        {
            for (SlotState s : accountSlots.values())
            {
                persisted.add(ExportProtocol.PersistedGeSlot.builder()
                    .offerId(s.offerId)
                    .slot(s.slot)
                    .accountKey(s.accountKey)
                    .rsn(s.rsn)
                    .side(s.side)
                    .itemId(s.itemId)
                    .itemName(s.itemName)
                    .totalQuantity(s.totalQuantity)
                    .filledQuantity(s.filledQuantity)
                    .offerUnitPrice(s.offerUnitPrice)
                    .totalGp(s.totalGp)
                    .accumulatedGeTax(s.accumulatedGeTax)
                    .status(s.status)
                    .baselineOnly(s.baselineOnly)
                    .referenceWikiPrice(s.referenceWikiPrice)
                    .referenceGePrice(s.referenceGePrice)
                    .referenceHaPrice(s.referenceHaPrice)
                    .startedAtMs(s.startedAtMs)
                    .updatedAtMs(s.updatedAtMs)
                    .build());

                if (!"active".equals(s.status))
                {
                    continue;
                }

                active.add(ExportProtocol.ActiveGeOffer.builder()
                    .offerId(s.offerId)
                    .slot(s.slot)
                    .accountKey(s.accountKey)
                    .rsn(s.rsn)
                    .side(s.side)
                    .itemId(s.itemId)
                    .itemName(s.itemName)
                    .totalQuantity(s.totalQuantity)
                    .filledQuantity(s.filledQuantity)
                    .offerUnitPrice(s.offerUnitPrice)
                    .totalGp(s.totalGp)
                    .state(s.status)
                    .referenceWikiPrice(s.referenceWikiPrice)
                    .referenceGePrice(s.referenceGePrice)
                    .referenceHaPrice(s.referenceHaPrice)
                    .startedAtMs(s.startedAtMs)
                    .updatedAtMs(s.updatedAtMs)
                    .build());
            }
        }

        active.sort(Comparator.comparing(ExportProtocol.ActiveGeOffer::getAccountKey)
            .thenComparingInt(ExportProtocol.ActiveGeOffer::getSlot));
        persisted.sort(Comparator.comparing(ExportProtocol.PersistedGeSlot::getAccountKey)
            .thenComparingInt(ExportProtocol.PersistedGeSlot::getSlot));

        activeOffersSink.accept(ExportProtocol.ActiveOffersSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .offers(active)
            .build());

        if (slotStateSink != null)
        {
            slotStateSink.accept(ExportProtocol.GeSlotStateSnapshot.builder()
                .schemaVersion(ExportProtocol.SCHEMA_VERSION)
                .updatedAtMs(nowMs)
                .slots(persisted)
                .build());
        }
    }

    private static String resolveSide(GrandExchangeOfferState state)
    {
        switch (state)
        {
            case BUYING:
            case BOUGHT:
            case CANCELLED_BUY:
                return "buy";
            case SELLING:
            case SOLD:
            case CANCELLED_SELL:
                return "sell";
            default:
                return null;
        }
    }

    private static String resolveStatus(GrandExchangeOfferState state)
    {
        switch (state)
        {
            case BUYING:
            case SELLING:
                return "active";
            case BOUGHT:
            case SOLD:
                return "completed";
            case CANCELLED_BUY:
            case CANCELLED_SELL:
                return "cancelled";
            default:
                return null;
        }
    }
}

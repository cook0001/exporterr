package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.runelite.api.gameval.ItemID;

public class PlayerTradeTracker
{
    public static final long PLATINUM_TOKEN_VALUE = 1000L;

    private final ItemLookup itemLookup;
    private final Consumer<ExportProtocol.TradeEvent> eventSink;

    private boolean tradeActive;
    private boolean offersFrozen;
    private String counterpartyRsn;
    private Map<Integer, Long> myOffer = new HashMap<>();
    private Map<Integer, Long> otherOffer = new HashMap<>();

    public PlayerTradeTracker(ItemLookup itemLookup, Consumer<ExportProtocol.TradeEvent> eventSink)
    {
        this.itemLookup = itemLookup;
        this.eventSink = eventSink;
    }

    public boolean isTradeActive()
    {
        return tradeActive;
    }

    public void onTradeOpened(String counterpartyRaw)
    {
        this.tradeActive = true;
        this.offersFrozen = false;
        this.counterpartyRsn = parseCounterpartyRsn(counterpartyRaw);
        this.myOffer.clear();
        this.otherOffer.clear();
    }

    public void onTradeConfirmOpened(String counterpartyRaw)
    {
        this.tradeActive = true;
        this.offersFrozen = true;
        updateCounterparty(counterpartyRaw);
    }

    public void updateCounterparty(String counterpartyRaw)
    {
        if (!tradeActive)
        {
            return;
        }
        String parsed = parseCounterpartyRsn(counterpartyRaw);
        if (!parsed.isEmpty())
        {
            this.counterpartyRsn = parsed;
        }
    }

    public void updateMyOffer(Map<Integer, Long> canonicalItems)
    {
        if (offersFrozen)
        {
            return;
        }
        this.tradeActive = true;
        this.myOffer = new HashMap<>(canonicalItems);
    }

    public void updateOtherOffer(Map<Integer, Long> canonicalItems)
    {
        if (offersFrozen)
        {
            return;
        }
        this.tradeActive = true;
        this.otherOffer = new HashMap<>(canonicalItems);
    }

    public void onTradeAccepted(String accountKey, String rsn, int world, long nowMs)
    {
        if (!tradeActive || accountKey == null || accountKey.isEmpty())
        {
            reset();
            return;
        }

        long givenGp = extractCurrencyGp(myOffer);
        long receivedGp = extractCurrencyGp(otherOffer);
        List<ExportProtocol.TradeItemLine> givenItems = extractNonCurrencyItems(myOffer);
        List<ExportProtocol.TradeItemLine> receivedItems = extractNonCurrencyItems(otherOffer);

        boolean myEmpty = givenGp == 0L && givenItems.isEmpty();
        boolean otherEmpty = receivedGp == 0L && receivedItems.isEmpty();

        if (myEmpty && otherEmpty)
        {
            reset();
            return;
        }

        String classification;
        String transferDirection = null;
        if (myEmpty || otherEmpty)
        {
            classification = "transfer";
            transferDirection = myEmpty ? "inbound" : "outbound";
        }
        else if (givenItems.isEmpty() && givenGp > 0L && !receivedItems.isEmpty() && receivedGp == 0L)
        {
            classification = "buy";
        }
        else if (!givenItems.isEmpty() && givenGp == 0L && receivedItems.isEmpty() && receivedGp > 0L)
        {
            classification = "sell";
        }
        else
        {
            classification = "swap";
        }

        ExportProtocol.TradeEvent event = ExportProtocol.TradeEvent.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .eventId(UUID.randomUUID().toString())
            .eventType("player_trade")
            .timestampMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .world(world)
            .counterpartyRsn(counterpartyRsn != null && !counterpartyRsn.isEmpty() ? counterpartyRsn : "Unknown Player")
            .classification(classification)
            .transferDirection(transferDirection)
            .givenGp(givenGp)
            .receivedGp(receivedGp)
            .givenItems(givenItems)
            .receivedItems(receivedItems)
            .build();

        reset();
        eventSink.accept(event);
    }

    public void onTradeCancelled()
    {
        reset();
    }

    public void reset()
    {
        tradeActive = false;
        offersFrozen = false;
        counterpartyRsn = null;
        myOffer.clear();
        otherOffer.clear();
    }

    private long extractCurrencyGp(Map<Integer, Long> offer)
    {
        long coins = offer.getOrDefault(ItemID.COINS, 0L);
        long platinum = offer.getOrDefault(ItemID.PLATINUM, 0L);
        return coins + (platinum * PLATINUM_TOKEN_VALUE);
    }

    private List<ExportProtocol.TradeItemLine> extractNonCurrencyItems(Map<Integer, Long> offer)
    {
        List<ExportProtocol.TradeItemLine> lines = new ArrayList<>();
        for (Map.Entry<Integer, Long> entry : offer.entrySet())
        {
            int itemId = entry.getKey();
            long qty = entry.getValue();
            if (qty <= 0L || itemId == ItemID.COINS || itemId == ItemID.PLATINUM)
            {
                continue;
            }
            ItemLookup.ItemInfo info = itemLookup.lookup(itemId);
            lines.add(ExportProtocol.TradeItemLine.builder()
                .itemId(itemId)
                .itemName(info != null ? info.getName() : ("Item " + itemId))
                .quantity((int) Math.min(Integer.MAX_VALUE, qty))
                .referenceWikiPrice(info != null ? info.getWikiPrice() : 0L)
                .referenceGePrice(info != null ? info.getGePrice() : 0L)
                .referenceHaPrice(info != null ? info.getHaPrice() : 0)
                .build());
        }
        lines.sort(Comparator.comparingInt(ExportProtocol.TradeItemLine::getItemId));
        return lines;
    }

    public static String parseCounterpartyRsn(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return "";
        }
        String text = raw
            .replace("<br>", " ")
            .replaceAll("<[^>]*>", "")
            .replace('\u00A0', ' ')
            .trim();
        String lower = text.toLowerCase();
        String prefix = "trading with:";
        int idx = lower.indexOf(prefix);
        if (idx >= 0)
        {
            text = text.substring(idx + prefix.length()).trim();
        }
        return text;
    }
}

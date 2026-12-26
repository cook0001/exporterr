package com.exporterr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.util.Filepath;
import net.runelite.http.api.RuneLiteAPI;
import org.junit.Assert;
import org.junit.Test;

public class TradeTrackersTest
{
    private static ItemLookup stubLookup()
    {
        Map<Integer, ItemLookup.ItemInfo> map = new HashMap<>();
        map.put(453, new ItemLookup.ItemInfo(453, "Coal", 160, 155, 27, 45, 13000, false, true));
        map.put(536, new ItemLookup.ItemInfo(536, "Dragon bones", 3820, 3849, 96, 160, 7500, true, true));
        map.put(560, new ItemLookup.ItemInfo(560, "Death rune", 190, 185, 108, 180, 25000, false, true));
        map.put(4151, new ItemLookup.ItemInfo(4151, "Abyssal whip", 1_500_000, 1_480_000, 72_000, 120_000, 70, true, true));
        map.put(13190, new ItemLookup.ItemInfo(13190, "Old school bond", 14_000_000, 14_000_000, 0, 0, 100, false, true));
        map.put(20997, new ItemLookup.ItemInfo(20997, "Twisted bow", 1_650_000_000L, 1_650_000_000L, 2_400_000, 4_000_000, 8, true, true));

        return new ItemLookup()
        {
            @Override
            public int canonicalize(int itemId)
            {
                return itemId == 454 ? 453 : itemId;
            }

            @Override
            public ItemInfo lookup(int itemId)
            {
                int id = canonicalize(itemId);
                return map.getOrDefault(id, new ItemInfo(id, "Item " + id, 100, 100, 60, 100, 1000, false, true));
            }
        };
    }

    @Test
    public void testGeTaxCalculationRules()
    {
        Assert.assertEquals(0L, GeTaxUtil.taxPerItem(453, 49L));
        Assert.assertEquals(1L, GeTaxUtil.taxPerItem(453, 50L));
        Assert.assertEquals(30_000L, GeTaxUtil.taxPerItem(4151, 1_500_000L));
        Assert.assertEquals(5_000_000L, GeTaxUtil.taxPerItem(20997, 1_650_000_000L));
        Assert.assertEquals(0L, GeTaxUtil.taxPerItem(13190, 14_000_000L));
        Assert.assertEquals(0L, GeTaxUtil.totalTax(453, 40_000L, 1_000));
        Assert.assertEquals(10_000_000L, GeTaxUtil.totalTax(20997, 3_300_000_000L, 2));
    }

    @Test
    public void testGeOfferConsolidationDoublePacketsAndLoginReplay()
    {
        List<ExportProtocol.TradeEvent> events = new ArrayList<>();
        List<ExportProtocol.ActiveOffersSnapshot> activeSnapshots = new ArrayList<>();
        List<ExportProtocol.GeSlotStateSnapshot> persistedSnapshots = new ArrayList<>();
        GeOfferTracker tracker = new GeOfferTracker(stubLookup(), events::add, activeSnapshots::add, persistedSnapshots::add);

        tracker.onOfferChanged("acct1", "MainRSN", 444, 1, GrandExchangeOfferState.SELLING, 536, 1000, 1000, 3905, 3_905_000, true, 100L);
        tracker.onOfferChanged("acct1", "MainRSN", 444, 1, GrandExchangeOfferState.SOLD, 536, 1000, 1000, 3905, 3_905_000, true, 110L);
        Assert.assertEquals(0, events.size());
        Assert.assertTrue(activeSnapshots.get(activeSnapshots.size() - 1).getOffers().isEmpty());

        tracker.onOfferChanged("acct1", "MainRSN", 444, 1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0, false, 200L);

        tracker.onOfferChanged("acct1", "MainRSN", 444, 0, GrandExchangeOfferState.BUYING, 453, 1000, 0, 155, 0, false, 1000L);
        Assert.assertEquals(0, events.size());
        Assert.assertEquals(1, activeSnapshots.get(activeSnapshots.size() - 1).getOffers().size());

        tracker.onOfferChanged("acct1", "MainRSN", 444, 0, GrandExchangeOfferState.BUYING, 453, 1000, 300, 155, 46_200, false, 2000L);
        Assert.assertEquals(1, events.size());
        String offerId = events.get(0).getOfferId();

        tracker.onOfferChanged("acct1", "MainRSN", 306, 0, GrandExchangeOfferState.BUYING, 453, 1000, 300, 155, 46_200, true, 3000L);
        Assert.assertEquals(1, events.size());

        tracker.onOfferChanged("acct1", "MainRSN", 306, 0, GrandExchangeOfferState.BOUGHT, 453, 1000, 1000, 155, 154_000, false, 4000L);
        tracker.onOfferChanged("acct1", "MainRSN", 306, 0, GrandExchangeOfferState.BOUGHT, 453, 1000, 1000, 155, 154_000, false, 4600L);
        Assert.assertEquals(2, events.size());
        Assert.assertEquals(offerId, events.get(1).getOfferId());
        Assert.assertEquals("completed", events.get(1).getStatus());

        GeOfferTracker restarted = new GeOfferTracker(stubLookup(), events::add, activeSnapshots::add, persistedSnapshots::add);
        restarted.restoreFromSlotStateSnapshot(persistedSnapshots.get(persistedSnapshots.size() - 1));
        restarted.onOfferChanged("acct1", "MainRSN", 306, 0, GrandExchangeOfferState.BUYING, 453, 1000, 1000, 155, 154_000, true, 5000L);
        restarted.onOfferChanged("acct1", "MainRSN", 306, 0, GrandExchangeOfferState.BOUGHT, 453, 1000, 1000, 155, 154_000, true, 5010L);
        Assert.assertEquals(2, events.size());

        restarted.onOfferChanged("acct1", "MainRSN", 306, 2, GrandExchangeOfferState.SELLING, 536, 100, 40, 3900, 156_000, false, 6000L);
        restarted.onOfferChanged("acct1", "MainRSN", 306, 2, GrandExchangeOfferState.CANCELLED_SELL, 536, 100, 40, 3900, 156_000, false, 7000L);
        restarted.onOfferChanged("acct1", "MainRSN", 306, 2, GrandExchangeOfferState.CANCELLED_SELL, 536, 100, 40, 3900, 156_000, false, 7600L);
        Assert.assertEquals(4, events.size());
        Assert.assertEquals("cancelled", events.get(3).getStatus());
        Assert.assertEquals(events.get(2).getOfferId(), events.get(3).getOfferId());
    }

    @Test
    public void testGeTaxPerFillAccumulation()
    {
        List<ExportProtocol.TradeEvent> events = new ArrayList<>();
        GeOfferTracker tracker = new GeOfferTracker(stubLookup(), events::add, snap -> {}, slots -> {});

        tracker.onOfferChanged("acct1", "MainRSN", 302, 0, GrandExchangeOfferState.SELLING, 453, 200, 100, 49, 4_900, false, 1000L);
        tracker.onOfferChanged("acct1", "MainRSN", 302, 0, GrandExchangeOfferState.SOLD, 453, 200, 200, 49, 14_900, false, 2000L);

        Assert.assertEquals(2, events.size());
        Assert.assertEquals(Long.valueOf(0L), events.get(0).getGeTax());
        Assert.assertEquals(Long.valueOf(200L), events.get(1).getGeTax());
    }

    @Test
    public void testShopGroupingNonGpIgnoreAndOffThreadFlushSafety()
    {
        List<ExportProtocol.TradeEvent> events = new ArrayList<>();
        AtomicBoolean disallowLookup = new AtomicBoolean(false);
        ItemLookup base = stubLookup();
        ItemLookup guarded = new ItemLookup()
        {
            @Override
            public int canonicalize(int itemId)
            {
                return base.canonicalize(itemId);
            }

            @Override
            public ItemInfo lookup(int itemId)
            {
                if (disallowLookup.get())
                {
                    throw new AssertionError("flushPending must not call ItemLookup off ClientThread");
                }
                return base.lookup(itemId);
            }
        };

        ShopTradeTracker tracker = new ShopTradeTracker(guarded, events::add);
        Map<Integer, Long> inv = new HashMap<>();
        inv.put(ItemID.COINS, 100_000L);
        tracker.onShopOpened("<col=ff981f>Aubury's Rune Shop.</col>", inv);

        inv.put(ItemID.COINS, 90_500L);
        inv.put(560, 50L);
        tracker.onInventoryChanged("acct1", "MainRSN", 302, inv, 1000L);

        inv.put(ItemID.COINS, 80_200L);
        inv.put(560, 100L);
        tracker.onInventoryChanged("acct1", "MainRSN", 302, inv, 1500L);

        inv.put(6529, 500L);
        tracker.onInventoryChanged("acct1", "MainRSN", 302, inv, 1800L);

        disallowLookup.set(true);
        tracker.onShopClosed();

        Assert.assertEquals(1, events.size());
        ExportProtocol.TradeEvent e = events.get(0);
        Assert.assertEquals("shop_trade", e.getEventType());
        Assert.assertEquals("buy", e.getSide());
        Assert.assertEquals(Integer.valueOf(560), e.getItemId());
        Assert.assertEquals("Death rune", e.getItemName());
        Assert.assertEquals(Integer.valueOf(100), e.getQuantity());
        Assert.assertEquals(Long.valueOf(19_800L), e.getTotalGp());
        Assert.assertEquals("Aubury's Rune Shop.", e.getShopName());
    }

    @Test
    public void testPlayerTradeClassificationAndConfirmFreeze()
    {
        List<ExportProtocol.TradeEvent> events = new ArrayList<>();
        PlayerTradeTracker tracker = new PlayerTradeTracker(stubLookup(), events::add);

        tracker.onTradeOpened("Trading with: ClanMate");
        tracker.updateMyOffer(Map.of(ItemID.PLATINUM, 1450L));
        tracker.updateOtherOffer(Map.of(4151, 1L));
        tracker.onTradeConfirmOpened("Trading with:<br>ClanMate");
        tracker.updateMyOffer(Map.of());
        tracker.updateOtherOffer(Map.of());
        tracker.onTradeAccepted("acct1", "MainRSN", 302, 1000L);

        Assert.assertEquals(1, events.size());
        Assert.assertEquals("buy", events.get(0).getClassification());
        Assert.assertEquals("ClanMate", events.get(0).getCounterpartyRsn());
        Assert.assertEquals(Long.valueOf(1_450_000L), events.get(0).getGivenGp());
        Assert.assertEquals(1, events.get(0).getReceivedItems().size());

        tracker.onTradeOpened("Trading with:<br>BarterBro");
        tracker.updateMyOffer(Map.of(4151, 1L));
        tracker.updateOtherOffer(Map.of(560, 8000L));
        tracker.onTradeConfirmOpened("Trading with:<br>BarterBro");
        tracker.onTradeAccepted("acct1", "MainRSN", 302, 2000L);

        Assert.assertEquals(2, events.size());
        Assert.assertEquals("swap", events.get(1).getClassification());

        tracker.onTradeOpened("Trading with: RaidLead");
        tracker.updateMyOffer(Map.of());
        tracker.updateOtherOffer(Map.of(ItemID.COINS, 25_000_000L));
        tracker.onTradeConfirmOpened("Trading with: RaidLead");
        tracker.onTradeAccepted("acct1", "MainRSN", 302, 3000L);

        Assert.assertEquals(3, events.size());
        Assert.assertEquals("transfer", events.get(2).getClassification());
        Assert.assertEquals("inbound", events.get(2).getTransferDirection());
        Assert.assertEquals(Long.valueOf(25_000_000L), events.get(2).getReceivedGp());
    }

    @Test
    public void testExportFileWriterRoundTrip() throws Exception
    {
        Path tmp = Files.createTempDirectory("exporterr-test");
        ExportFileWriter writer = new ExportFileWriter(Filepath.Unchecked.getRooted(tmp), RuneLiteAPI.GSON);
        ExportProtocol.GeSlotStateSnapshot slotSnap = ExportProtocol.GeSlotStateSnapshot.builder()
            .schemaVersion(1)
            .updatedAtMs(1234L)
            .slots(List.of(ExportProtocol.PersistedGeSlot.builder()
                .offerId("offer-1")
                .slot(0)
                .accountKey("acct1")
                .rsn("MainRSN")
                .side("buy")
                .itemId(453)
                .itemName("Coal")
                .totalQuantity(500)
                .filledQuantity(100)
                .offerUnitPrice(155)
                .totalGp(15_500)
                .status("active")
                .build()))
            .build();
        writer.writeGeSlotStates(slotSnap);

        ExportProtocol.GeSlotStateSnapshot loaded = writer.readGeSlotStates().orElseThrow();
        Assert.assertEquals(1, loaded.getSlots().size());
        Assert.assertEquals("offer-1", loaded.getSlots().get(0).getOfferId());

        writer.appendTradeEvent(ExportProtocol.TradeEvent.builder()
            .schemaVersion(1)
            .eventId("evt-1")
            .eventType("shop_trade")
            .timestampMs(5000L)
            .accountKey("acct1")
            .rsn("MainRSN")
            .side("buy")
            .itemId(560)
            .itemName("Death rune")
            .quantity(50)
            .totalGp(9500L)
            .shopName("Aubury's Rune Shop.")
            .build());

        List<String> lines = Files.readAllLines(tmp.resolve("events/trades.jsonl"));
        Assert.assertEquals(1, lines.size());
        Assert.assertTrue(lines.get(0).contains("\"evt-1\""));
    }
}

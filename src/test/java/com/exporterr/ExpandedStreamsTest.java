package com.exporterr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Item;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemStack;
import net.runelite.client.util.Filepath;
import net.runelite.http.api.RuneLiteAPI;
import org.junit.Assert;
import org.junit.Test;

public class ExpandedStreamsTest
{
    private static ItemLookup stubLookup()
    {
        Map<Integer, ItemLookup.ItemInfo> map = new HashMap<>();
        map.put(453, new ItemLookup.ItemInfo(453, "Coal", 160, 155, 27, 45, 13_000, false, true));
        map.put(536, new ItemLookup.ItemInfo(536, "Dragon bones", 3_800, 3_750, 96, 160, 7_500, true, true));
        map.put(4151, new ItemLookup.ItemInfo(4151, "Abyssal whip", 1_500_000, 1_480_000, 72_000, 120_000, 70, true, true));
        map.put(11284, new ItemLookup.ItemInfo(11284, "Dragonfire shield", 2_700_000, 2_650_000, 1_200_000, 2_000_000, 8, true, true));

        return new ItemLookup()
        {
            @Override
            public int canonicalize(int itemId)
            {
                return itemId == 537 ? 536 : itemId;
            }

            @Override
            public ItemInfo lookup(int itemId)
            {
                int id = canonicalize(itemId);
                return map.getOrDefault(id, new ItemInfo(id, "Item " + id, 100, 100, 60, 100, 500, false, true));
            }
        };
    }

    @Test
    public void testContainerSnapshotsAndNetWorthPersistence()
    {
        List<ExportProtocol.ContainersSnapshot> emitted = new ArrayList<>();
        ContainerSnapshotTracker tracker = new ContainerSnapshotTracker(stubLookup(), (acct, snap) -> emitted.add(snap));

        Item[] bank = new Item[] {
            new Item(536, 1000),
            new Item(ItemID.PLATINUM, 500)
        };
        tracker.updateContainer("acct1", "MainRSN", 444, ContainerSnapshotTracker.ContainerKind.BANK, bank, 1000L);

        Item[] eq = new Item[14];
        eq[EquipmentInventorySlot.WEAPON.getSlotIdx()] = new Item(4151, 1);
        tracker.updateContainer("acct1", "MainRSN", 444, ContainerSnapshotTracker.ContainerKind.EQUIPMENT, eq, 1000L);

        Item[] inv = new Item[] {
            new Item(ItemID.COINS, 200_000)
        };
        tracker.updateContainer("acct1", "MainRSN", 444, ContainerSnapshotTracker.ContainerKind.INVENTORY, inv, 1000L);

        tracker.flushIfDirty("acct1", 1000L);
        Assert.assertEquals(1, emitted.size());
        ExportProtocol.ContainersSnapshot snap = emitted.get(0);
        Assert.assertEquals(4_300_000L, snap.getBankTotalWikiGp());
        Assert.assertEquals(1_500_000L, snap.getEquipmentTotalWikiGp());
        Assert.assertEquals(200_000L, snap.getInventoryTotalWikiGp());
        Assert.assertEquals(6_000_000L, snap.getCombinedNetWorthWikiGp());
        Assert.assertEquals("WEAPON", snap.getEquipment().get(0).getEquipmentSlot());

        ContainerSnapshotTracker restarted = new ContainerSnapshotTracker(stubLookup(), (acct, s) -> emitted.add(s));
        restarted.restoreFromSnapshot("acct1", snap);
        restarted.updateContainer("acct1", "MainRSN", 444, ContainerSnapshotTracker.ContainerKind.INVENTORY, new Item[] { new Item(ItemID.COINS, 250_000) }, 2000L);
        restarted.flushIfDirty("acct1", 2000L);
        Assert.assertEquals(2, emitted.size());
        Assert.assertEquals(4_300_000L, emitted.get(1).getBankTotalWikiGp());
        Assert.assertEquals(6_050_000L, emitted.get(1).getCombinedNetWorthWikiGp());
    }

    @Test
    public void testLootDropMergingAndDeduplication()
    {
        List<ExportProtocol.LootDropEvent> events = new ArrayList<>();
        LootDropTracker tracker = new LootDropTracker(stubLookup(), events::add);

        List<ItemStack> drop = List.of(
            new ItemStack(536, 1),
            new ItemStack(537, 2),
            new ItemStack(ItemID.COINS, 5_000)
        );

        tracker.recordLoot("acct1", "MainRSN", 444, "Vorkath", 732, "NPC", 1, drop, 10_000L);
        tracker.recordLoot("acct1", "MainRSN", 444, "Vorkath", 732, "NPC", 1, drop, 10_100L);
        Assert.assertEquals(1, events.size());

        ExportProtocol.LootDropEvent e = events.get(0);
        Assert.assertEquals("Vorkath", e.getSourceName());
        Assert.assertEquals(2, e.getItems().size());
        Assert.assertEquals(3 * 3_800L + 5_000L, e.getTotalWikiValue());

        tracker.recordLoot("acct1", "MainRSN", 444, "Vorkath", 732, "NPC", 1, drop, 15_000L);
        Assert.assertEquals(2, events.size());
    }

    @Test
    public void testGeBuyLimitRollingWindowAndOfferIntegration()
    {
        List<ExportProtocol.GeLimitsSnapshot> limitSnapshots = new ArrayList<>();
        GeBuyLimitTracker limitTracker = new GeBuyLimitTracker(stubLookup(), (acct, snap) -> limitSnapshots.add(snap));
        GeOfferTracker offerTracker = new GeOfferTracker(
            stubLookup(),
            evt -> {},
            active -> {},
            slots -> {},
            limitTracker::recordBuyFill
        );

        offerTracker.onOfferChanged("acct1", "MainRSN", 444, 0, GrandExchangeOfferState.BUYING, 11284, 8, 3, 2_600_000, 7_800_000, false, 1_000L);
        offerTracker.onOfferChanged("acct1", "MainRSN", 444, 0, GrandExchangeOfferState.BOUGHT, 11284, 8, 8, 2_600_000, 20_800_000, false, 5_000L);

        Assert.assertEquals(2, limitSnapshots.size());
        ExportProtocol.GeBuyLimitEntry entry = limitSnapshots.get(1).getLimits().get(0);
        Assert.assertEquals(11284, entry.getItemId());
        Assert.assertEquals(8, entry.getGeLimit());
        Assert.assertEquals(8, entry.getBoughtInWindow());
        Assert.assertEquals(0, entry.getRemainingLimit());
        Assert.assertEquals(1_000L + GeBuyLimitTracker.FOUR_HOURS_MS, entry.getResetsAtMs());

        limitTracker.pruneAndPublishIfChanged("acct1", "MainRSN", 1_000L + GeBuyLimitTracker.FOUR_HOURS_MS + 1L);
        Assert.assertEquals(3, limitSnapshots.size());
        Assert.assertTrue(limitSnapshots.get(2).getLimits().isEmpty());
    }

    @Test
    public void testBirdHouseDecoding()
    {
        ExportProtocol.BirdHouseEntry empty = ActivitiesExporter.decodeBirdHouse("MEADOW_NORTH", "Meadow North", 1626, 0, 1000L);
        Assert.assertEquals("EMPTY", empty.getState());
        Assert.assertNull(empty.getTier());

        ExportProtocol.BirdHouseEntry builtNormal = ActivitiesExporter.decodeBirdHouse("MEADOW_NORTH", "Meadow North", 1626, 1, 1000L);
        Assert.assertEquals("BUILT", builtNormal.getState());
        Assert.assertEquals("Normal", builtNormal.getTier());
        Assert.assertEquals(0L, builtNormal.getReadyAtMs());

        ExportProtocol.BirdHouseEntry seededRedwood = ActivitiesExporter.decodeBirdHouse("VALLEY_SOUTH", "Valley South", 1629, 27, 50_000L);
        Assert.assertEquals("SEEDED", seededRedwood.getState());
        Assert.assertEquals("Redwood", seededRedwood.getTier());
        Assert.assertEquals(50_000L + 50L * 60L * 1000L, seededRedwood.getReadyAtMs());

        ExportProtocol.BirdHouseEntry unknown = ActivitiesExporter.decodeBirdHouse("VALLEY_SOUTH", "Valley South", 1629, -1, 0L);
        Assert.assertEquals("UNKNOWN", unknown.getState());
    }

    @Test
    public void testAccountKeySanitizationAndExpandedFileWriterRoundTrips() throws Exception
    {
        Assert.assertEquals("rsprofile.CwDxPPxf", ExportFileWriter.sanitizeAccountKey("rsprofile.CwDxPPxf"));
        Assert.assertEquals("rsn_my_alt", ExportFileWriter.sanitizeAccountKey("rsn:my alt"));
        Assert.assertEquals("unknown", ExportFileWriter.sanitizeAccountKey(".."));
        Assert.assertEquals("a_b_c", ExportFileWriter.sanitizeAccountKey("a/b\\c"));

        Path tmp = Files.createTempDirectory("exporterr-expanded");
        ExportFileWriter writer = new ExportFileWriter(Filepath.Unchecked.getRooted(tmp), RuneLiteAPI.GSON);
        writer.ensureDirectories();

        writer.writeStatus(ExportProtocol.ExportStatus.builder()
            .schemaVersion(1)
            .pluginVersion(ExportProtocol.PLUGIN_VERSION)
            .loggedIn(true)
            .accountKey("rsprofile.abc")
            .rsn("Main")
            .world(444)
            .lastHeartbeatMs(1000L)
            .enabledStreams(List.of("trades", "catalog"))
            .build());
        Assert.assertTrue(Files.exists(tmp.resolve("status.json")));

        writer.appendLootEvent(ExportProtocol.LootDropEvent.builder()
            .schemaVersion(1)
            .eventId("loot-1")
            .eventType("loot_drop")
            .timestampMs(1000L)
            .accountKey("rsprofile.abc")
            .rsn("Main")
            .sourceName("Vorkath")
            .recordType("NPC")
            .totalWikiValue(50_000L)
            .build());

        List<String> lootLines = Files.readAllLines(tmp.resolve("events/loot.jsonl"));
        Assert.assertEquals(1, lootLines.size());
        Assert.assertTrue(lootLines.get(0).contains("\"Vorkath\""));

        writer.writeGeLimits("rsprofile.abc", ExportProtocol.GeLimitsSnapshot.builder()
            .schemaVersion(1)
            .updatedAtMs(2000L)
            .accountKey("rsprofile.abc")
            .rsn("Main")
            .limits(List.of(ExportProtocol.GeBuyLimitEntry.builder()
                .itemId(453)
                .itemName("Coal")
                .geLimit(13_000)
                .boughtInWindow(5_000)
                .remainingLimit(8_000)
                .windowStartedAtMs(1000L)
                .resetsAtMs(1000L + GeBuyLimitTracker.FOUR_HOURS_MS)
                .lastBuyAtMs(2000L)
                .build()))
            .build());

        ExportProtocol.GeLimitsSnapshot loadedLimits = writer.readGeLimits("rsprofile.abc").orElseThrow();
        Assert.assertEquals(1, loadedLimits.getLimits().size());
        Assert.assertEquals(8_000, loadedLimits.getLimits().get(0).getRemainingLimit());
    }
}

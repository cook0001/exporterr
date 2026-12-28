package com.exporterr;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Item;
import net.runelite.api.gameval.DBTableID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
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
                if (itemId == 537)
                {
                    return 536;
                }
                if (itemId == 14032)
                {
                    return 4151;
                }
                return itemId;
            }

            @Override
            public boolean isPlaceholder(int rawItemId)
            {
                return rawItemId == 14032;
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

    @Test
    public void testBankPlaceholdersExcludedFromBankSnapshotAndNetWorth()
    {
        List<ExportProtocol.ContainersSnapshot> emitted = new ArrayList<>();
        ContainerSnapshotTracker tracker = new ContainerSnapshotTracker(stubLookup(), (acct, snap) -> emitted.add(snap));

        Item[] bank = new Item[] {
            new Item(536, 10),
            new Item(14032, 1) // Abyssal whip bank placeholder
        };
        tracker.updateContainer("acct1", "MainRSN", 444, ContainerSnapshotTracker.ContainerKind.BANK, bank, 1000L);
        tracker.flushIfDirty("acct1", 1000L);

        Assert.assertEquals(1, emitted.size());
        ExportProtocol.ContainersSnapshot snap = emitted.get(0);
        Assert.assertEquals(1, snap.getBank().size());
        Assert.assertEquals(536, snap.getBank().get(0).getItemId());
        Assert.assertEquals(38_000L, snap.getBankTotalWikiGp());
    }

    @Test
    public void testSlayerDbTableResolutionRegularBossKonarAndClear()
    {
        Map<Integer, Integer> varps = new HashMap<>();
        Map<Integer, Integer> varbits = new HashMap<>();
        Client client = stubSlayerClient(varps, varbits);

        // Regular Nieve task: Trolls (targetId=18)
        varps.put(VarPlayerID.SLAYER_COUNT, 168);
        varps.put(VarPlayerID.SLAYER_COUNT_ORIGINAL, 168);
        varps.put(VarPlayerID.SLAYER_TARGET, 18);
        varps.put(VarPlayerID.SLAYER_AREA, 0);
        varbits.put(VarbitID.SLAYER_MASTER, 6);
        varbits.put(VarbitID.SLAYER_POINTS, 48);
        varbits.put(VarbitID.SLAYER_TASKS_COMPLETED, 8);

        ExportProtocol.SlayerTaskState trolls = ActivitiesExporter.readSlayer(client, null);
        Assert.assertEquals("Trolls", trolls.getTaskName());
        Assert.assertNull(trolls.getTaskLocation());
        Assert.assertEquals(18, trolls.getTargetId());
        Assert.assertEquals(168, trolls.getRemainingCount());
        Assert.assertEquals(168, trolls.getInitialAmount());
        Assert.assertEquals(8, trolls.getStreak());

        // Konar location-restricted task: Metal dragons (targetId=127, areaId=5)
        varps.put(VarPlayerID.SLAYER_COUNT, 36);
        varps.put(VarPlayerID.SLAYER_COUNT_ORIGINAL, 36);
        varps.put(VarPlayerID.SLAYER_TARGET, 127);
        varps.put(VarPlayerID.SLAYER_AREA, 5);
        varbits.put(VarbitID.SLAYER_MASTER, 8);

        ExportProtocol.SlayerTaskState konar = ActivitiesExporter.readSlayer(client, null);
        Assert.assertEquals("Metal dragons", konar.getTaskName());
        Assert.assertEquals("Catacombs of Kourend", konar.getTaskLocation());

        // Boss task (targetId=98, bossId=12) with Krystilia streak & negative modifier
        varps.put(VarPlayerID.SLAYER_COUNT, 20);
        varps.put(VarPlayerID.SLAYER_COUNT_ORIGINAL, 25);
        varps.put(VarPlayerID.SLAYER_TARGET, 98);
        varps.put(VarPlayerID.SLAYER_AREA, 0);
        varbits.put(VarbitID.SLAYER_TARGET_BOSSID, 12);
        varbits.put(VarbitID.SLAYER_MASTER, 7);
        varbits.put(VarbitID.SLAYER_WILDERNESS_TASKS_COMPLETED, 14);
        varbits.put(VarbitID.SLAYER_MODIFIER_ID, 2);
        varbits.put(VarbitID.SLAYER_MODIFIER_NEGATIVE, 1);
        varbits.put(VarbitID.SLAYER_MODIFIER_VALUE, 5);

        ExportProtocol.SlayerTaskState boss = ActivitiesExporter.readSlayer(client, null);
        Assert.assertEquals("Vorkath", boss.getTaskName());
        Assert.assertNull(boss.getTaskLocation());
        Assert.assertEquals(20, boss.getInitialAmount());
        Assert.assertEquals(14, boss.getStreak());

        // Completed task clears name and location
        varps.put(VarPlayerID.SLAYER_COUNT, 0);
        ExportProtocol.SlayerTaskState done = ActivitiesExporter.readSlayer(client, null);
        Assert.assertNull(done.getTaskName());
        Assert.assertNull(done.getTaskLocation());
        Assert.assertEquals(0, done.getRemainingCount());
    }

    @Test
    public void testKaramjaDiaryRequiresValueTwoForEasyMedHard()
    {
        Map<Integer, Integer> varps = new HashMap<>();
        Map<Integer, Integer> varbits = new HashMap<>();
        Client client = stubSlayerClient(varps, varbits);

        // Value 1 means in-progress for Karamja Easy/Med/Hard, not completed
        varbits.put(VarbitID.ATJUN_EASY_DONE, 1);
        varbits.put(VarbitID.ATJUN_MED_DONE, 1);
        varbits.put(VarbitID.ATJUN_HARD_DONE, 1);
        varbits.put(VarbitID.KARAMJA_DIARY_ELITE_COMPLETE, 0);

        ExportProtocol.DiaryRegionProgress inProg = ProgressionExporter.readAllDiaries(client).stream()
            .filter(d -> "Karamja".equals(d.getRegion()))
            .findFirst()
            .orElseThrow();
        Assert.assertFalse(inProg.isEasy());
        Assert.assertFalse(inProg.isMedium());
        Assert.assertFalse(inProg.isHard());
        Assert.assertFalse(inProg.isElite());

        varbits.put(VarbitID.ATJUN_EASY_DONE, 2);
        varbits.put(VarbitID.ATJUN_MED_DONE, 2);
        varbits.put(VarbitID.ATJUN_HARD_DONE, 2);
        varbits.put(VarbitID.KARAMJA_DIARY_ELITE_COMPLETE, 1);

        ExportProtocol.DiaryRegionProgress done = ProgressionExporter.readAllDiaries(client).stream()
            .filter(d -> "Karamja".equals(d.getRegion()))
            .findFirst()
            .orElseThrow();
        Assert.assertTrue(done.isEasy());
        Assert.assertTrue(done.isMedium());
        Assert.assertTrue(done.isHard());
        Assert.assertTrue(done.isElite());
    }

    @Test
    public void testPvpArenaPointsExportAndFileRoundTrip() throws Exception
    {
        Map<Integer, Integer> varps = new HashMap<>();
        Map<Integer, Integer> varbits = new HashMap<>();
        Client client = stubSlayerClient(varps, varbits);

        varbits.put(VarbitID.PVPA_POINTS_CURRENCY, 240);
        varbits.put(VarbitID.PVPA_RANK_POINTS, 1512);

        ExportProtocol.PvpArenaState state = ActivitiesExporter.readPvpArena(client);
        Assert.assertEquals(240, state.getRewardPoints());
        Assert.assertEquals(1512, state.getRankPoints());

        ActivitiesExporter exporter = new ActivitiesExporter();
        ExportProtocol.ActivitiesSnapshot first = exporter.captureIfChanged(client, null, "rsprofile.abc", "Main", 3000L, false);
        Assert.assertNotNull(first);
        Assert.assertEquals(240, first.getPvpArena().getRewardPoints());
        Assert.assertNull(exporter.captureIfChanged(client, null, "rsprofile.abc", "Main", 3100L, false));

        varbits.put(VarbitID.PVPA_POINTS_CURRENCY, 252);
        ExportProtocol.ActivitiesSnapshot updated = exporter.captureIfChanged(client, null, "rsprofile.abc", "Main", 3200L, false);
        Assert.assertNotNull(updated);
        Assert.assertEquals(252, updated.getPvpArena().getRewardPoints());

        Path tmp = Files.createTempDirectory("exporterr-pvp-arena");
        ExportFileWriter writer = new ExportFileWriter(Filepath.Unchecked.getRooted(tmp), RuneLiteAPI.GSON);
        writer.ensureDirectories();
        writer.writeActivities("rsprofile.abc", updated);

        ExportProtocol.ActivitiesSnapshot loaded = writer.readActivities("rsprofile.abc").orElseThrow();
        Assert.assertNotNull(loaded.getPvpArena());
        Assert.assertEquals(252, loaded.getPvpArena().getRewardPoints());
        Assert.assertEquals(1512, loaded.getPvpArena().getRankPoints());
    }

    private static Client stubSlayerClient(Map<Integer, Integer> varps, Map<Integer, Integer> varbits)
    {
        return (Client) Proxy.newProxyInstance(
            Client.class.getClassLoader(),
            new Class<?>[] { Client.class },
            (proxy, method, args) ->
            {
                String name = method.getName();
                if ("getVarpValue".equals(name))
                {
                    return varps.getOrDefault((Integer) args[0], 0);
                }
                if ("getVarbitValue".equals(name))
                {
                    return varbits.getOrDefault((Integer) args[0], 0);
                }
                if ("getDBRowsByValue".equals(name))
                {
                    int tableId = (Integer) args[0];
                    int colId = (Integer) args[1];
                    Object val = args[3];
                    if (tableId == DBTableID.SlayerTask.ID && colId == DBTableID.SlayerTask.COL_ID)
                    {
                        if (Integer.valueOf(18).equals(val)) return List.of(1018);
                        if (Integer.valueOf(127).equals(val)) return List.of(1127);
                    }
                    if (tableId == DBTableID.SlayerTaskSublist.ID && colId == DBTableID.SlayerTaskSublist.COL_TASK_SUBTABLE_ID)
                    {
                        if (Integer.valueOf(12).equals(val)) return List.of(2012);
                    }
                    if (tableId == DBTableID.SlayerArea.ID && colId == DBTableID.SlayerArea.COL_AREA_ID)
                    {
                        if (Integer.valueOf(5).equals(val)) return List.of(3005);
                    }
                    return List.of();
                }
                if ("getDBTableField".equals(name))
                {
                    int rowId = (Integer) args[0];
                    int colId = (Integer) args[1];
                    if (rowId == 1018 && colId == DBTableID.SlayerTask.COL_NAME_UPPERCASE) return new Object[] { "Trolls" };
                    if (rowId == 1127 && colId == DBTableID.SlayerTask.COL_NAME_UPPERCASE) return new Object[] { "Metal dragons" };
                    if (rowId == 2012 && colId == DBTableID.SlayerTaskSublist.COL_TASK) return new Object[] { 9012 };
                    if (rowId == 9012 && colId == DBTableID.SlayerTask.COL_NAME_UPPERCASE) return new Object[] { "Vorkath" };
                    if (rowId == 3005 && colId == DBTableID.SlayerArea.COL_AREA_NAME_IN_HELPER) return new Object[] { "Catacombs of Kourend" };
                    return new Object[0];
                }
                return null;
            }
        );
    }
}

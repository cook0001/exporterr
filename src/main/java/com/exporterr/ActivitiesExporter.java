package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.runelite.api.Client;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.kingdomofmiscellania.KingdomConfig;
import net.runelite.client.plugins.slayer.SlayerConfig;

public class ActivitiesExporter
{
    private static final String TIMETRACKING_GROUP = "timetracking";
    private static final long BIRDHOUSE_DURATION_MS = 50L * 60L * 1000L;
    private static final int MAX_KINGDOM_APPROVAL = 127;

    private static final String[] BIRDHOUSE_TIERS = {
        "Normal", "Oak", "Willow", "Teak", "Maple", "Mahogany", "Yew", "Magic", "Redwood"
    };

    private static final Object[][] BIRDHOUSE_SPACES = {
        {"MEADOW_NORTH", "Mushroom Meadow (North)", VarPlayerID.BIRDHOUSE_TRANSMIT_A},
        {"MEADOW_SOUTH", "Mushroom Meadow (South)", VarPlayerID.BIRDHOUSE_TRANSMIT_B},
        {"VALLEY_NORTH", "Verdant Valley (Northeast)", VarPlayerID.BIRDHOUSE_TRANSMIT_C},
        {"VALLEY_SOUTH", "Verdant Valley (Southwest)", VarPlayerID.BIRDHOUSE_TRANSMIT_D}
    };

    private final Map<String, String> lastFingerprintByAccount = new HashMap<>();
    private final Map<String, ExportProtocol.KingdomState> lastKingdomByAccount = new HashMap<>();

    public void restoreFromSnapshot(String accountKey, ExportProtocol.ActivitiesSnapshot snapshot)
    {
        if (accountKey != null && snapshot != null && snapshot.getKingdom() != null)
        {
            lastKingdomByAccount.putIfAbsent(accountKey, snapshot.getKingdom());
        }
    }

    public ExportProtocol.ActivitiesSnapshot captureIfChanged(
        Client client,
        ConfigManager configManager,
        String accountKey,
        String rsn,
        long nowMs,
        boolean force
    )
    {
        if (accountKey == null || accountKey.isEmpty())
        {
            return null;
        }

        ExportProtocol.SlayerTaskState slayer = readSlayer(client, configManager);
        List<ExportProtocol.BirdHouseEntry> birdHouses = readBirdHouses(client, configManager, nowMs);
        List<ExportProtocol.FarmingPatchEntry> farmingPatches = readFarmingPatches(configManager);
        boolean autoweed = "1".equals(configManager.getRSProfileConfiguration(TIMETRACKING_GROUP, "autoweed"));
        Integer farmTickOffset = parseInteger(configManager.getRSProfileConfiguration(TIMETRACKING_GROUP, "farmTickOffset"));
        ExportProtocol.KingdomState kingdom = readKingdom(client, configManager, accountKey, nowMs);
        ExportProtocol.TearsOfGuthixState tog = readTearsOfGuthix(client);

        ExportProtocol.ActivitiesSnapshot snapshot = ExportProtocol.ActivitiesSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .slayer(slayer)
            .birdHouses(birdHouses)
            .farmingAutoweed(autoweed)
            .farmTickOffset(farmTickOffset)
            .farmingPatches(farmingPatches)
            .kingdom(kingdom)
            .tearsOfGuthix(tog)
            .build();

        String fingerprint = buildFingerprint(snapshot);
        if (!force && Objects.equals(lastFingerprintByAccount.get(accountKey), fingerprint))
        {
            return null;
        }
        lastFingerprintByAccount.put(accountKey, fingerprint);
        return snapshot;
    }

    private static ExportProtocol.SlayerTaskState readSlayer(Client client, ConfigManager configManager)
    {
        int remaining = client.getVarpValue(VarPlayerID.SLAYER_COUNT);
        int original = client.getVarpValue(VarPlayerID.SLAYER_COUNT_ORIGINAL);
        int targetId = client.getVarpValue(VarPlayerID.SLAYER_TARGET);
        int areaId = client.getVarpValue(VarPlayerID.SLAYER_AREA);
        int masterId = client.getVarbitValue(VarbitID.SLAYER_MASTER);
        int points = client.getVarbitValue(VarbitID.SLAYER_POINTS);
        int streak = client.getVarbitValue(VarbitID.SLAYER_TASKS_COMPLETED);

        String taskName = configManager.getRSProfileConfiguration(SlayerConfig.GROUP_NAME, SlayerConfig.TASK_NAME_KEY);
        String taskLocation = configManager.getRSProfileConfiguration(SlayerConfig.GROUP_NAME, SlayerConfig.TASK_LOC_KEY);
        Integer cfgInitial = parseInteger(configManager.getRSProfileConfiguration(SlayerConfig.GROUP_NAME, SlayerConfig.INIT_AMOUNT_KEY));
        Integer cfgPoints = parseInteger(configManager.getRSProfileConfiguration(SlayerConfig.GROUP_NAME, SlayerConfig.POINTS_KEY));
        Integer cfgStreak = parseInteger(configManager.getRSProfileConfiguration(SlayerConfig.GROUP_NAME, SlayerConfig.STREAK_KEY));

        if (remaining <= 0)
        {
            taskName = null;
            taskLocation = null;
        }

        return ExportProtocol.SlayerTaskState.builder()
            .taskName(taskName != null && !taskName.isBlank() ? taskName : null)
            .taskLocation(taskLocation != null && !taskLocation.isBlank() ? taskLocation : null)
            .targetId(targetId)
            .areaId(areaId)
            .masterId(masterId)
            .remainingCount(Math.max(0, remaining))
            .initialAmount(original > 0 ? original : (cfgInitial != null ? Math.max(0, cfgInitial) : 0))
            .points(points > 0 ? points : (cfgPoints != null ? Math.max(0, cfgPoints) : 0))
            .streak(streak > 0 ? streak : (cfgStreak != null ? Math.max(0, cfgStreak) : 0))
            .build();
    }

    private static List<ExportProtocol.BirdHouseEntry> readBirdHouses(
        Client client,
        ConfigManager configManager,
        long nowMs
    )
    {
        List<ExportProtocol.BirdHouseEntry> list = new ArrayList<>(BIRDHOUSE_SPACES.length);
        for (Object[] def : BIRDHOUSE_SPACES)
        {
            String space = (String) def[0];
            String label = (String) def[1];
            int varpId = (Integer) def[2];

            int rawValue = -1;
            long lastUpdatedMs = 0L;

            String persisted = configManager.getRSProfileConfiguration(TIMETRACKING_GROUP, "birdhouse." + varpId);
            if (persisted != null && persisted.contains(":"))
            {
                String[] parts = persisted.split(":");
                if (parts.length == 2)
                {
                    Integer parsedVal = parseInteger(parts[0]);
                    Long parsedSec = parseLong(parts[1]);
                    if (parsedVal != null)
                    {
                        rawValue = parsedVal;
                    }
                    if (parsedSec != null && parsedSec > 0L)
                    {
                        lastUpdatedMs = parsedSec * 1000L;
                    }
                }
            }

            int liveValue = client.getVarpValue(varpId);
            if (liveValue > 0 && liveValue != rawValue)
            {
                rawValue = liveValue;
                if (lastUpdatedMs == 0L)
                {
                    lastUpdatedMs = nowMs;
                }
            }

            list.add(decodeBirdHouse(space, label, varpId, rawValue, lastUpdatedMs));
        }
        return list;
    }

    public static ExportProtocol.BirdHouseEntry decodeBirdHouse(
        String space,
        String label,
        int varpId,
        int rawValue,
        long lastUpdatedMs
    )
    {
        String state;
        String tier = null;
        long readyAtMs = 0L;

        if (rawValue < 0 || rawValue > BIRDHOUSE_TIERS.length * 3)
        {
            state = "UNKNOWN";
        }
        else if (rawValue == 0)
        {
            state = "EMPTY";
        }
        else
        {
            int tierIndex = (rawValue - 1) / 3;
            tier = BIRDHOUSE_TIERS[tierIndex];
            if (rawValue % 3 == 0)
            {
                state = "SEEDED";
                if (lastUpdatedMs > 0L)
                {
                    readyAtMs = lastUpdatedMs + BIRDHOUSE_DURATION_MS;
                }
            }
            else
            {
                state = "BUILT";
            }
        }

        return ExportProtocol.BirdHouseEntry.builder()
            .space(space)
            .label(label)
            .varpId(varpId)
            .rawValue(rawValue)
            .tier(tier)
            .state(state)
            .lastUpdatedMs(lastUpdatedMs)
            .readyAtMs(readyAtMs)
            .build();
    }

    private static List<ExportProtocol.FarmingPatchEntry> readFarmingPatches(ConfigManager configManager)
    {
        List<ExportProtocol.FarmingPatchEntry> patches = new ArrayList<>();
        String rsProfileKey = configManager.getRSProfileKey();
        if (rsProfileKey == null || !rsProfileKey.startsWith("rsprofile"))
        {
            return patches;
        }
        List<String> keys = configManager.getRSProfileConfigurationKeys(TIMETRACKING_GROUP, rsProfileKey, "");
        if (keys == null || keys.isEmpty())
        {
            return patches;
        }
        for (String subKey : keys)
        {
            int dot = subKey.indexOf('.');
            if (dot <= 0)
            {
                continue;
            }
            Integer regionId = parseInteger(subKey.substring(0, dot));
            Integer varbitId = parseInteger(subKey.substring(dot + 1));
            if (regionId == null || varbitId == null)
            {
                continue;
            }
            String value = configManager.getRSProfileConfiguration(TIMETRACKING_GROUP, subKey);
            if (value == null || !value.contains(":"))
            {
                continue;
            }
            String[] parts = value.split(":");
            if (parts.length != 2)
            {
                continue;
            }
            Integer rawVal = parseInteger(parts[0]);
            Long tsSec = parseLong(parts[1]);
            if (rawVal == null || tsSec == null)
            {
                continue;
            }
            patches.add(ExportProtocol.FarmingPatchEntry.builder()
                .key(subKey)
                .regionId(regionId)
                .varbitId(varbitId)
                .rawValue(rawVal)
                .lastUpdatedMs(tsSec * 1000L)
                .build());
        }
        patches.sort(Comparator.comparingInt(ExportProtocol.FarmingPatchEntry::getRegionId)
            .thenComparingInt(ExportProtocol.FarmingPatchEntry::getVarbitId));
        return patches;
    }

    private ExportProtocol.KingdomState readKingdom(
        Client client,
        ConfigManager configManager,
        String accountKey,
        long nowMs
    )
    {
        int liveCoffer = client.getVarbitValue(VarbitID.MISC_COFFERS);
        int liveApproval = client.getVarbitValue(VarbitID.MISC_APPROVAL);

        Integer cfgCoffer = parseInteger(configManager.getRSProfileConfiguration(KingdomConfig.CONFIG_GROUP_NAME, "coffer"));
        Integer cfgApproval = parseInteger(configManager.getRSProfileConfiguration(KingdomConfig.CONFIG_GROUP_NAME, "approval"));

        ExportProtocol.KingdomState prev = lastKingdomByAccount.get(accountKey);

        int coffer = liveCoffer > 0 ? liveCoffer
            : (cfgCoffer != null && cfgCoffer > 0 ? cfgCoffer : (prev != null ? prev.getCofferGp() : 0));
        int approvalRaw = liveApproval > 0 ? liveApproval
            : (cfgApproval != null && cfgApproval > 0 ? cfgApproval : (prev != null ? prev.getApprovalRaw() : 0));

        Map<String, Integer> workers = new LinkedHashMap<>();
        int wood = client.getVarbitValue(VarbitID.MISC_POINTS_WOOD);
        int herb = client.getVarbitValue(VarbitID.MISC_POINTS_HERB);
        int fish = client.getVarbitValue(VarbitID.MISC_POINTS_FISH);
        int mine = client.getVarbitValue(VarbitID.MISC_POINTS_MINE);
        int rareWood = client.getVarbitValue(VarbitID.MISC_POINTS_RAREWOOD);
        int farm = client.getVarbitValue(VarbitID.MISC_POINTS_FARM);

        boolean hasLiveWorkers = (wood + herb + fish + mine + rareWood + farm) > 0;
        if (hasLiveWorkers)
        {
            workers.put("wood", wood);
            workers.put("herb", herb);
            workers.put("fish", fish);
            workers.put("mine", mine);
            workers.put("rareWood", rareWood);
            workers.put("farm", farm);
        }
        else if (prev != null && prev.getWorkerAllocations() != null)
        {
            workers.putAll(prev.getWorkerAllocations());
        }

        double approvalPct = Math.round(((Math.min(MAX_KINGDOM_APPROVAL, Math.max(0, approvalRaw)) * 100.0) / MAX_KINGDOM_APPROVAL) * 10.0) / 10.0;
        long changedMs = (liveCoffer > 0 || liveApproval > 0) ? nowMs : (prev != null ? prev.getLastChangedMs() : 0L);

        ExportProtocol.KingdomState state = ExportProtocol.KingdomState.builder()
            .cofferGp(Math.max(0, coffer))
            .approvalRaw(Math.max(0, approvalRaw))
            .approvalPercent(approvalPct)
            .lastChangedMs(changedMs)
            .workerAllocations(workers)
            .build();
        lastKingdomByAccount.put(accountKey, state);
        return state;
    }

    private static ExportProtocol.TearsOfGuthixState readTearsOfGuthix(Client client)
    {
        int countdown = client.getVarbitValue(VarbitID.TOG_COUNTDOWN);
        int qpBeforeReturn = client.getVarbitValue(VarbitID.TOG_QP_BEFORE_RETURN);
        return ExportProtocol.TearsOfGuthixState.builder()
            .countdownVarbit(countdown)
            .qpBeforeReturn(qpBeforeReturn)
            .ready(countdown == 0)
            .build();
    }

    private static String buildFingerprint(ExportProtocol.ActivitiesSnapshot s)
    {
        return Objects.toString(s.getSlayer())
            + "|" + Objects.toString(s.getBirdHouses())
            + "|" + s.isFarmingAutoweed()
            + "|" + s.getFarmTickOffset()
            + "|" + Objects.toString(s.getFarmingPatches())
            + "|" + Objects.toString(s.getKingdom())
            + "|" + Objects.toString(s.getTearsOfGuthix());
    }

    private static Integer parseInteger(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return null;
        }
        try
        {
            return Integer.parseInt(raw.trim());
        }
        catch (NumberFormatException ex)
        {
            return null;
        }
    }

    private static Long parseLong(String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return null;
        }
        try
        {
            return Long.parseLong(raw.trim());
        }
        catch (NumberFormatException ex)
        {
            return null;
        }
    }
}

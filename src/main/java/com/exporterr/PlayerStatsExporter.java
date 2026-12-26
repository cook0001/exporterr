package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.gameval.VarbitID;

public class PlayerStatsExporter
{
    public static final long MIN_EXPORT_INTERVAL_MS = 60_000L;

    private final Map<String, String> lastFingerprintByAccount = new HashMap<>();
    private final Map<String, Integer> lastTotalLevelByAccount = new HashMap<>();
    private final Map<String, Long> lastExportTimeByAccount = new HashMap<>();

    public ExportProtocol.PlayerStatsSnapshot captureIfChanged(
        Client client,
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

        List<ExportProtocol.SkillEntry> skills = new ArrayList<>();
        long totalXp = 0L;
        for (Skill skill : Skill.values())
        {
            if ("Overall".equalsIgnoreCase(skill.getName()))
            {
                continue;
            }
            int realLevel = client.getRealSkillLevel(skill);
            int xp = client.getSkillExperience(skill);
            totalXp += xp;
            skills.add(ExportProtocol.SkillEntry.builder()
                .skill(skill.getName())
                .level(realLevel)
                .xp(xp)
                .members(skill.isMembers())
                .build());
        }

        Player local = client.getLocalPlayer();
        int combatLevel = local != null ? local.getCombatLevel() : 0;
        int totalLevel = client.getTotalLevel();

        String accountType = resolveAccountType(client.getVarbitValue(VarbitID.IRONMAN));
        List<String> worldTypes = new ArrayList<>();
        EnumSet<WorldType> wt = client.getWorldType();
        if (wt != null)
        {
            for (WorldType type : wt)
            {
                worldTypes.add(type.name());
            }
            worldTypes.sort(Comparator.naturalOrder());
        }

        ExportProtocol.PlayerStatsSnapshot snapshot = ExportProtocol.PlayerStatsSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .world(client.getWorld())
            .accountType(accountType)
            .worldTypes(worldTypes)
            .combatLevel(combatLevel)
            .totalLevel(totalLevel)
            .totalXp(totalXp)
            .skills(skills)
            .build();

        String fingerprint = buildFingerprint(snapshot);
        if (!force && Objects.equals(lastFingerprintByAccount.get(accountKey), fingerprint))
        {
            return null;
        }

        Integer prevTotalLevel = lastTotalLevelByAccount.get(accountKey);
        boolean levelChanged = prevTotalLevel != null && prevTotalLevel != totalLevel;
        long lastExportMs = lastExportTimeByAccount.getOrDefault(accountKey, 0L);
        if (!force && !levelChanged && lastExportMs > 0L && (nowMs - lastExportMs) < MIN_EXPORT_INTERVAL_MS)
        {
            return null;
        }

        lastFingerprintByAccount.put(accountKey, fingerprint);
        lastTotalLevelByAccount.put(accountKey, totalLevel);
        lastExportTimeByAccount.put(accountKey, nowMs);
        return snapshot;
    }

    public static String resolveAccountType(int ironmanVarbit)
    {
        switch (ironmanVarbit)
        {
            case 1: return "IRONMAN";
            case 2: return "ULTIMATE_IRONMAN";
            case 3: return "HARDCORE_IRONMAN";
            case 4: return "GROUP_IRONMAN";
            case 5: return "HARDCORE_GROUP_IRONMAN";
            case 6: return "UNRANKED_GROUP_IRONMAN";
            default: return "NORMAL";
        }
    }

    private static String buildFingerprint(ExportProtocol.PlayerStatsSnapshot s)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(s.getRsn()).append('|')
            .append(s.getWorld()).append('|')
            .append(s.getAccountType()).append('|')
            .append(s.getCombatLevel()).append('|')
            .append(s.getTotalLevel()).append('|')
            .append(s.getTotalXp());
        for (ExportProtocol.SkillEntry sk : s.getSkills())
        {
            sb.append('|').append(sk.getLevel()).append(':').append(sk.getXp());
        }
        return sb.toString();
    }
}

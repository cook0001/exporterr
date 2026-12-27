package com.exporterr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.runelite.api.Client;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;

public class ProgressionExporter
{
    private final Map<String, String> lastFingerprintByAccount = new HashMap<>();

    public ExportProtocol.ProgressionSnapshot captureIfChanged(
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

        List<ExportProtocol.QuestEntry> quests = new ArrayList<>();
        int finished = 0;
        int inProgress = 0;
        int notStarted = 0;

        for (Quest quest : Quest.values())
        {
            QuestState state;
            try
            {
                state = quest.getState(client);
            }
            catch (Exception ex)
            {
                continue;
            }
            if (state == null)
            {
                continue;
            }
            switch (state)
            {
                case FINISHED:
                    finished++;
                    break;
                case IN_PROGRESS:
                    inProgress++;
                    break;
                default:
                    notStarted++;
                    break;
            }
            quests.add(ExportProtocol.QuestEntry.builder()
                .id(quest.getId())
                .name(quest.getName())
                .state(state.name())
                .build());
        }
        quests.sort(Comparator.comparing(ExportProtocol.QuestEntry::getName, String.CASE_INSENSITIVE_ORDER));

        List<ExportProtocol.DiaryRegionProgress> diaries = readAllDiaries(client);
        int completedTiers = 0;
        for (ExportProtocol.DiaryRegionProgress d : diaries)
        {
            if (d.isEasy()) completedTiers++;
            if (d.isMedium()) completedTiers++;
            if (d.isHard()) completedTiers++;
            if (d.isElite()) completedTiers++;
        }

        int questPoints = client.getVarpValue(VarPlayerID.QP);

        ExportProtocol.ProgressionSnapshot snapshot = ExportProtocol.ProgressionSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(rsn)
            .questPoints(questPoints)
            .finishedQuests(finished)
            .inProgressQuests(inProgress)
            .notStartedQuests(notStarted)
            .completedDiaryTiers(completedTiers)
            .totalDiaryTiers(diaries.size() * 4)
            .quests(quests)
            .diaries(diaries)
            .build();

        String fingerprint = buildFingerprint(snapshot);
        if (!force && Objects.equals(lastFingerprintByAccount.get(accountKey), fingerprint))
        {
            return null;
        }
        lastFingerprintByAccount.put(accountKey, fingerprint);
        return snapshot;
    }

    static List<ExportProtocol.DiaryRegionProgress> readAllDiaries(Client client)
    {
        List<ExportProtocol.DiaryRegionProgress> list = new ArrayList<>(12);
        list.add(diary(client, "Ardougne",
            VarbitID.ARDOUGNE_DIARY_EASY_COMPLETE,
            VarbitID.ARDOUGNE_DIARY_MEDIUM_COMPLETE,
            VarbitID.ARDOUGNE_DIARY_HARD_COMPLETE,
            VarbitID.ARDOUGNE_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Desert",
            VarbitID.DESERT_DIARY_EASY_COMPLETE,
            VarbitID.DESERT_DIARY_MEDIUM_COMPLETE,
            VarbitID.DESERT_DIARY_HARD_COMPLETE,
            VarbitID.DESERT_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Falador",
            VarbitID.FALADOR_DIARY_EASY_COMPLETE,
            VarbitID.FALADOR_DIARY_MEDIUM_COMPLETE,
            VarbitID.FALADOR_DIARY_HARD_COMPLETE,
            VarbitID.FALADOR_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Fremennik",
            VarbitID.FREMENNIK_DIARY_EASY_COMPLETE,
            VarbitID.FREMENNIK_DIARY_MEDIUM_COMPLETE,
            VarbitID.FREMENNIK_DIARY_HARD_COMPLETE,
            VarbitID.FREMENNIK_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Kandarin",
            VarbitID.KANDARIN_DIARY_EASY_COMPLETE,
            VarbitID.KANDARIN_DIARY_MEDIUM_COMPLETE,
            VarbitID.KANDARIN_DIARY_HARD_COMPLETE,
            VarbitID.KANDARIN_DIARY_ELITE_COMPLETE));
        // Karamja Easy/Med/Hard use legacy varbits: 0 = not started, 1 = in progress, 2 = complete.
        list.add(ExportProtocol.DiaryRegionProgress.builder()
            .region("Karamja")
            .easy(client.getVarbitValue(VarbitID.ATJUN_EASY_DONE) >= 2)
            .medium(client.getVarbitValue(VarbitID.ATJUN_MED_DONE) >= 2)
            .hard(client.getVarbitValue(VarbitID.ATJUN_HARD_DONE) >= 2)
            .elite(client.getVarbitValue(VarbitID.KARAMJA_DIARY_ELITE_COMPLETE) > 0)
            .build());
        list.add(diary(client, "Kourend & Kebos",
            VarbitID.KOUREND_DIARY_EASY_COMPLETE,
            VarbitID.KOUREND_DIARY_MEDIUM_COMPLETE,
            VarbitID.KOUREND_DIARY_HARD_COMPLETE,
            VarbitID.KOUREND_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Lumbridge & Draynor",
            VarbitID.LUMBRIDGE_DIARY_EASY_COMPLETE,
            VarbitID.LUMBRIDGE_DIARY_MEDIUM_COMPLETE,
            VarbitID.LUMBRIDGE_DIARY_HARD_COMPLETE,
            VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Morytania",
            VarbitID.MORYTANIA_DIARY_EASY_COMPLETE,
            VarbitID.MORYTANIA_DIARY_MEDIUM_COMPLETE,
            VarbitID.MORYTANIA_DIARY_HARD_COMPLETE,
            VarbitID.MORYTANIA_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Varrock",
            VarbitID.VARROCK_DIARY_EASY_COMPLETE,
            VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE,
            VarbitID.VARROCK_DIARY_HARD_COMPLETE,
            VarbitID.VARROCK_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Western Provinces",
            VarbitID.WESTERN_DIARY_EASY_COMPLETE,
            VarbitID.WESTERN_DIARY_MEDIUM_COMPLETE,
            VarbitID.WESTERN_DIARY_HARD_COMPLETE,
            VarbitID.WESTERN_DIARY_ELITE_COMPLETE));
        list.add(diary(client, "Wilderness",
            VarbitID.WILDERNESS_DIARY_EASY_COMPLETE,
            VarbitID.WILDERNESS_DIARY_MEDIUM_COMPLETE,
            VarbitID.WILDERNESS_DIARY_HARD_COMPLETE,
            VarbitID.WILDERNESS_DIARY_ELITE_COMPLETE));
        return list;
    }

    private static ExportProtocol.DiaryRegionProgress diary(
        Client client,
        String region,
        int easyVarbit,
        int mediumVarbit,
        int hardVarbit,
        int eliteVarbit
    )
    {
        return ExportProtocol.DiaryRegionProgress.builder()
            .region(region)
            .easy(client.getVarbitValue(easyVarbit) > 0)
            .medium(client.getVarbitValue(mediumVarbit) > 0)
            .hard(client.getVarbitValue(hardVarbit) > 0)
            .elite(client.getVarbitValue(eliteVarbit) > 0)
            .build();
    }

    private static String buildFingerprint(ExportProtocol.ProgressionSnapshot s)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(s.getQuestPoints()).append('|')
            .append(s.getFinishedQuests()).append('|')
            .append(s.getInProgressQuests()).append('|')
            .append(s.getCompletedDiaryTiers());
        for (ExportProtocol.QuestEntry q : s.getQuests())
        {
            sb.append('|').append(q.getId()).append(':').append(q.getState());
        }
        for (ExportProtocol.DiaryRegionProgress d : s.getDiaries())
        {
            sb.append('|').append(d.isEasy() ? '1' : '0')
                .append(d.isMedium() ? '1' : '0')
                .append(d.isHard() ? '1' : '0')
                .append(d.isElite() ? '1' : '0');
        }
        return sb.toString();
    }
}

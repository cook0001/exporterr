package com.exporterr;

import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

public final class ExportProtocol
{
    public static final int SCHEMA_VERSION = 1;
    public static final String PLUGIN_VERSION = "0.2.0";

    private ExportProtocol()
    {
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExportStatus
    {
        private int schemaVersion;
        private String pluginVersion;
        private boolean loggedIn;
        private String accountKey;
        private String rsn;
        private int world;
        private long lastHeartbeatMs;
        private List<String> enabledStreams;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CatalogItem
    {
        private int id;
        private String name;
        private long wikiPrice;
        private long gePrice;
        private int haPrice;
        private int storePrice;
        private int geLimit;
        private boolean members;
        private boolean tradeable;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CatalogSnapshot
    {
        private int schemaVersion;
        private long exportedAtMs;
        private List<CatalogItem> items;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActiveGeOffer
    {
        private String offerId;
        private int slot;
        private String accountKey;
        private String rsn;
        private String side;
        private int itemId;
        private String itemName;
        private int totalQuantity;
        private int filledQuantity;
        private long offerUnitPrice;
        private long totalGp;
        private String state;
        private long referenceWikiPrice;
        private long referenceGePrice;
        private int referenceHaPrice;
        private long startedAtMs;
        private long updatedAtMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActiveOffersSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private List<ActiveGeOffer> offers;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PersistedGeSlot
    {
        private String offerId;
        private int slot;
        private String accountKey;
        private String rsn;
        private String side;
        private int itemId;
        private String itemName;
        private int totalQuantity;
        private int filledQuantity;
        private long offerUnitPrice;
        private long totalGp;
        private long accumulatedGeTax;
        private String status;
        private boolean baselineOnly;
        private long referenceWikiPrice;
        private long referenceGePrice;
        private int referenceHaPrice;
        private long startedAtMs;
        private long updatedAtMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeSlotStateSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private List<PersistedGeSlot> slots;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FocusItemSignal
    {
        private int schemaVersion;
        private long triggeredAtMs;
        private String triggerSource;
        private int itemId;
        private String itemName;
        private long wikiPrice;
        private long gePrice;
        private int haPrice;
        private int geLimit;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TradeItemLine
    {
        private int itemId;
        private String itemName;
        private int quantity;
        private long referenceWikiPrice;
        private long referenceGePrice;
        private int referenceHaPrice;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TradeEvent
    {
        private int schemaVersion;
        private String eventId;
        private String eventType;
        private long timestampMs;
        private String accountKey;
        private String rsn;
        private int world;

        private String offerId;
        private Integer slot;
        private String status;
        private Integer totalQuantity;
        private Long offerUnitPrice;
        private Long geTax;

        private String side;
        private Integer itemId;
        private String itemName;
        private Integer quantity;
        private Long totalGp;
        private Long referenceWikiPrice;
        private Long referenceGePrice;
        private Integer referenceHaPrice;

        private String shopName;

        private String counterpartyRsn;
        private String classification;
        private String transferDirection;
        private Long givenGp;
        private Long receivedGp;
        private List<TradeItemLine> givenItems;
        private List<TradeItemLine> receivedItems;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ContainerItemEntry
    {
        private int slot;
        private String equipmentSlot;
        private int rawItemId;
        private int itemId;
        private String name;
        private int quantity;
        private long unitWikiPrice;
        private long unitGePrice;
        private int unitHaPrice;
        private long totalWikiValue;
        private long totalGeValue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ContainersSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private int world;
        private long inventoryUpdatedAtMs;
        private long equipmentUpdatedAtMs;
        private long bankUpdatedAtMs;
        private long seedVaultUpdatedAtMs;
        private long inventoryTotalWikiGp;
        private long equipmentTotalWikiGp;
        private long bankTotalWikiGp;
        private long seedVaultTotalWikiGp;
        private long combinedNetWorthWikiGp;
        private List<ContainerItemEntry> inventory;
        private List<ContainerItemEntry> equipment;
        private List<ContainerItemEntry> bank;
        private List<ContainerItemEntry> seedVault;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LootItemEntry
    {
        private int itemId;
        private String itemName;
        private int quantity;
        private long unitWikiPrice;
        private long unitGePrice;
        private int unitHaPrice;
        private long totalWikiValue;
        private long totalGeValue;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LootDropEvent
    {
        private int schemaVersion;
        private String eventId;
        private String eventType;
        private long timestampMs;
        private String accountKey;
        private String rsn;
        private int world;
        private String sourceName;
        private int combatLevel;
        private String recordType;
        private int killCountAmount;
        private long totalWikiValue;
        private long totalGeValue;
        private List<LootItemEntry> items;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillEntry
    {
        private String skill;
        private int level;
        private int xp;
        private boolean members;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlayerStatsSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private int world;
        private String accountType;
        private List<String> worldTypes;
        private int combatLevel;
        private int totalLevel;
        private long totalXp;
        private List<SkillEntry> skills;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class QuestEntry
    {
        private int id;
        private String name;
        private String state;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiaryRegionProgress
    {
        private String region;
        private boolean easy;
        private boolean medium;
        private boolean hard;
        private boolean elite;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProgressionSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private int questPoints;
        private int finishedQuests;
        private int inProgressQuests;
        private int notStartedQuests;
        private int completedDiaryTiers;
        private int totalDiaryTiers;
        private List<QuestEntry> quests;
        private List<DiaryRegionProgress> diaries;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SlayerTaskState
    {
        private String taskName;
        private String taskLocation;
        private int targetId;
        private int areaId;
        private int masterId;
        private int remainingCount;
        private int initialAmount;
        private int points;
        private int streak;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BirdHouseEntry
    {
        private String space;
        private String label;
        private int varpId;
        private int rawValue;
        private String tier;
        private String state;
        private long lastUpdatedMs;
        private long readyAtMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FarmingPatchEntry
    {
        private String key;
        private int regionId;
        private int varbitId;
        private int rawValue;
        private long lastUpdatedMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KingdomState
    {
        private int cofferGp;
        private int approvalRaw;
        private double approvalPercent;
        private long lastChangedMs;
        private Map<String, Integer> workerAllocations;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TearsOfGuthixState
    {
        private int countdownVarbit;
        private int qpBeforeReturn;
        private boolean ready;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PvpArenaState
    {
        private int rewardPoints;
        private int rankPoints;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActivitiesSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private SlayerTaskState slayer;
        private List<BirdHouseEntry> birdHouses;
        private boolean farmingAutoweed;
        private Integer farmTickOffset;
        private List<FarmingPatchEntry> farmingPatches;
        private KingdomState kingdom;
        private TearsOfGuthixState tearsOfGuthix;
        private PvpArenaState pvpArena;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeBuyLimitEntry
    {
        private int itemId;
        private String itemName;
        private int geLimit;
        private int boughtInWindow;
        private int remainingLimit;
        private long windowStartedAtMs;
        private long resetsAtMs;
        private long lastBuyAtMs;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeLimitsSnapshot
    {
        private int schemaVersion;
        private long updatedAtMs;
        private String accountKey;
        private String rsn;
        private List<GeBuyLimitEntry> limits;
    }
}

package com.exporterr;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;

@ConfigGroup("exporterr")
public interface ExporterrConfig extends Config
{
    @ConfigSection(
        name = "Trades & Prices",
        description = "Local catalog sync and item focus triggers written to ~/.runelite/plugin-data/exporterr/",
        position = 0
    )
    String coreSection = "coreSection";

    @ConfigSection(
        name = "Data Streams",
        description = "Toggle individual local JSON snapshots and append-only JSONL logs",
        position = 1
    )
    String streamsSection = "streamsSection";

    @Range(min = 1, max = 60)
    @ConfigItem(
        keyName = "catalogSyncMinutes",
        name = "Catalog Sync Interval (min)",
        description = "How often to refresh catalog.json from ItemManager",
        section = coreSection,
        position = 0
    )
    default int catalogSyncMinutes()
    {
        return 5;
    }

    @ConfigItem(
        keyName = "autoFocusGeOffer",
        name = "Auto-Export GE Focus Item",
        description = "Writes focus-item.json when selecting an item in the Grand Exchange setup screen",
        section = coreSection,
        position = 1
    )
    default boolean autoFocusGeOffer()
    {
        return true;
    }

    @ConfigItem(
        keyName = "enableMenuPriceCheck",
        name = "Right-Click 'Export Item Focus'",
        description = "Adds a right-click menu option on tradeable items to write focus-item.json",
        section = coreSection,
        position = 2
    )
    default boolean enableMenuPriceCheck()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportContainers",
        name = "Bank, Inventory & Gear",
        description = "Writes containers/<account>.json on login, logout, and bank or seed vault close",
        section = streamsSection,
        position = 0
    )
    default boolean exportContainers()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportLoot",
        name = "Loot Drops",
        description = "Appends NPC, boss, clue, chest, pickpocket, and PvP drops to events/loot.jsonl",
        section = streamsSection,
        position = 1
    )
    default boolean exportLoot()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportStats",
        name = "Skills & XP",
        description = "Writes stats/<account>.json with skill levels, XP, combat level, and account type",
        section = streamsSection,
        position = 2
    )
    default boolean exportStats()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportProgression",
        name = "Quests & Diaries",
        description = "Writes progression/<account>.json with quest states, quest points, and all 12 diaries",
        section = streamsSection,
        position = 3
    )
    default boolean exportProgression()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportActivities",
        name = "Slayer & Timers",
        description = "Writes activities/<account>.json with Slayer task, birdhouses, farming patches, Kingdom, and ToG",
        section = streamsSection,
        position = 4
    )
    default boolean exportActivities()
    {
        return true;
    }

    @ConfigItem(
        keyName = "exportGeLimits",
        name = "4-Hour GE Buy Limits",
        description = "Writes ge-limits/<account>.json tracking rolling 4-hour GE buy limit usage and reset times",
        section = streamsSection,
        position = 5
    )
    default boolean exportGeLimits()
    {
        return true;
    }
}

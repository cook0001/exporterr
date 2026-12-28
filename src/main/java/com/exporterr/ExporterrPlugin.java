package com.exporterr;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.MenuEntryAdded;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStats;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.kingdomofmiscellania.KingdomConfig;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.plugins.slayer.SlayerConfig;
import net.runelite.client.util.Filepath;

@Slf4j
@PluginDescriptor(
    name = "Exporterr",
    internalName = "exporterr",
    description = "Exports local JSON snapshots and JSONL logs of trades, prices, containers, loot, stats, quests, diaries, and timers",
    tags = {"export", "local", "trade", "ge", "grand exchange", "shop", "prices", "loot", "bank", "stats", "quests", "timers"}
)
public class ExporterrPlugin extends Plugin
{
    private static final int TRADE_OTHER_CONTAINER_ID = InventoryID.TRADEOFFER | 0x8000;
    private static final String CONFIG_GROUP = "exporterr";
    private static final String TIMETRACKING_GROUP = "timetracking";
    private static final long MAINTENANCE_INTERVAL_SECONDS = 60L;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ItemManager itemManager;

    @Inject
    private ConfigManager configManager;

    @Inject
    private Gson gson;

    @Inject
    private ScheduledExecutorService executor;

    @Inject
    private ExporterrConfig config;

    private final Object ioQueueLock = new Object();
    private final Deque<Runnable> ioQueue = new ArrayDeque<>();
    private boolean ioWorkerScheduled;
    private volatile boolean acceptingIo;

    private ScheduledFuture<?> maintenanceTask;
    private ExportFileWriter fileWriter;
    private GeOfferTracker geOfferTracker;
    private ShopTradeTracker shopTradeTracker;
    private PlayerTradeTracker playerTradeTracker;
    private ItemCatalogExporter catalogExporter;
    private ContainerSnapshotTracker containerTracker;
    private LootDropTracker lootDropTracker;
    private PlayerStatsExporter playerStatsExporter;
    private ProgressionExporter progressionExporter;
    private ActivitiesExporter activitiesExporter;
    private GeBuyLimitTracker geBuyLimitTracker;

    private final Set<String> restoreRequestedAccounts = new HashSet<>();
    private final Set<String> restoredAccounts = new HashSet<>();

    private boolean loginSyncInProgress;
    private int loginSyncTicksRemaining;
    private int tradeHiddenTicks;
    private long lastCatalogExportMs;
    private int lastGeFocusedItemId = -1;
    private int lastObservedTotalLevel = -1;

    private boolean statsDirty;
    private boolean progressionDirty;
    private boolean activitiesDirty;

    @Provides
    ExporterrConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(ExporterrConfig.class);
    }

    @Override
    protected void startUp() throws IOException
    {
        Filepath exportDir = getPluginDirectory();
        acceptingIo = true;
        initializeExportComponents(exportDir);

        enqueueIo(() ->
        {
            try
            {
                fileWriter.ensureDirectories();
            }
            catch (IOException ex)
            {
                log.warn("Failed to create Exporterr directories", ex);
            }

            Optional<ExportProtocol.GeSlotStateSnapshot> savedSlots = fileWriter.readGeSlotStates();
            Optional<ExportProtocol.ActiveOffersSnapshot> savedActive = fileWriter.readActiveOffers();

            clientThread.invokeLater(() ->
            {
                if (!acceptingIo)
                {
                    return;
                }
                savedSlots.ifPresent(geOfferTracker::restoreFromSlotStateSnapshot);
                savedActive.ifPresent(geOfferTracker::restoreFromActiveOffersSnapshot);

                GameState state = client.getGameState();
                if (state == GameState.LOGGED_IN)
                {
                    syncExistingGeOffers();
                    String accountKey = resolveAccountKey();
                    if (accountKey != null)
                    {
                        requestAccountRestore(accountKey, true);
                    }
                    syncCatalogNow();
                    writeStatus(true);
                }
                else if (state == GameState.LOGIN_SCREEN)
                {
                    syncCatalogNow();
                }
            });
        });

        writeStatus(false);
        maintenanceTask = executor.scheduleAtFixedRate(
            this::scheduledMaintenance,
            MAINTENANCE_INTERVAL_SECONDS,
            MAINTENANCE_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        );

        log.info("Exporterr started (dir={})", fileWriter.getBaseDir());
    }

    @Override
    protected void shutDown()
    {
        if (maintenanceTask != null)
        {
            maintenanceTask.cancel(false);
            maintenanceTask = null;
        }
        if (shopTradeTracker != null)
        {
            shopTradeTracker.onShopClosed();
        }
        if (playerTradeTracker != null)
        {
            playerTradeTracker.reset();
        }
        writeStatus(false);
        acceptingIo = false;
        log.info("Exporterr stopped");
    }

    private void initializeExportComponents(Filepath exportDir)
    {
        fileWriter = new ExportFileWriter(exportDir, gson);
        ItemLookup lookup = createItemLookup();

        geBuyLimitTracker = new GeBuyLimitTracker(
            lookup,
            (acct, snapshot) -> enqueueIo(() -> fileWriter.writeGeLimits(acct, snapshot))
        );

        geOfferTracker = new GeOfferTracker(
            lookup,
            event -> enqueueIo(() -> fileWriter.appendTradeEvent(event)),
            snapshot -> enqueueIo(() -> fileWriter.writeActiveOffers(snapshot)),
            slotState -> enqueueIo(() -> fileWriter.writeGeSlotStates(slotState)),
            (acct, rsn, itemId, deltaQty, nowMs) ->
            {
                if (config.exportGeLimits())
                {
                    requestAccountRestore(acct, false);
                    geBuyLimitTracker.recordBuyFill(acct, rsn, itemId, deltaQty, nowMs);
                }
            }
        );

        shopTradeTracker = new ShopTradeTracker(
            lookup,
            event -> enqueueIo(() -> fileWriter.appendTradeEvent(event))
        );

        playerTradeTracker = new PlayerTradeTracker(
            lookup,
            event -> enqueueIo(() -> fileWriter.appendTradeEvent(event))
        );

        containerTracker = new ContainerSnapshotTracker(
            lookup,
            (acct, snapshot) -> enqueueIo(() -> fileWriter.writeContainers(acct, snapshot))
        );

        lootDropTracker = new LootDropTracker(
            lookup,
            event -> enqueueIo(() -> fileWriter.appendLootEvent(event))
        );

        playerStatsExporter = new PlayerStatsExporter();
        progressionExporter = new ProgressionExporter();
        activitiesExporter = new ActivitiesExporter();
        catalogExporter = new ItemCatalogExporter(itemManager);

        restoreRequestedAccounts.clear();
        restoredAccounts.clear();
        lastCatalogExportMs = 0L;
        lastGeFocusedItemId = -1;
        lastObservedTotalLevel = -1;
        tradeHiddenTicks = 0;
        statsDirty = false;
        progressionDirty = false;
        activitiesDirty = false;
    }

    private void requestAccountRestore(String accountKey, boolean syncAfterRestore)
    {
        if (accountKey == null || accountKey.isEmpty())
        {
            return;
        }
        if (restoredAccounts.contains(accountKey))
        {
            if (syncAfterRestore)
            {
                syncAllSnapshotsNow(true);
            }
            return;
        }
        if (!restoreRequestedAccounts.add(accountKey))
        {
            return;
        }

        enqueueIo(() ->
        {
            Optional<ExportProtocol.ContainersSnapshot> savedContainers = fileWriter.readContainers(accountKey);
            Optional<ExportProtocol.ActivitiesSnapshot> savedActivities = fileWriter.readActivities(accountKey);
            Optional<ExportProtocol.GeLimitsSnapshot> savedLimits = fileWriter.readGeLimits(accountKey);

            clientThread.invokeLater(() ->
            {
                if (!acceptingIo)
                {
                    return;
                }
                long nowMs = System.currentTimeMillis();
                savedContainers.ifPresent(snap -> containerTracker.restoreFromSnapshot(accountKey, snap));
                savedActivities.ifPresent(snap -> activitiesExporter.restoreFromSnapshot(accountKey, snap));
                savedLimits.ifPresent(snap -> geBuyLimitTracker.restoreFromSnapshot(accountKey, snap, nowMs));
                restoredAccounts.add(accountKey);

                if (syncAfterRestore && client.getGameState() == GameState.LOGGED_IN
                    && accountKey.equals(resolveAccountKey()))
                {
                    syncAllSnapshotsNow(true);
                }
            });
        });
    }

    private ItemLookup createItemLookup()
    {
        return new ItemLookup()
        {
            @Override
            public int canonicalize(int itemId)
            {
                return itemManager.canonicalize(itemId);
            }

            @Override
            public boolean isPlaceholder(int rawItemId)
            {
                if (rawItemId <= 0)
                {
                    return false;
                }
                ItemComposition comp = itemManager.getItemComposition(rawItemId);
                return comp != null && comp.getPlaceholderTemplateId() != -1;
            }

            @Override
            public ItemInfo lookup(int itemId)
            {
                int canonical = itemManager.canonicalize(itemId);
                ItemComposition comp = itemManager.getItemComposition(canonical);
                ItemStats stats = itemManager.getItemStats(canonical);
                long wikiPrice = itemManager.getItemPriceWithSource(canonical, true);
                long gePrice = itemManager.getItemPriceWithSource(canonical, false);
                String name = comp != null && comp.getName() != null ? comp.getName() : ("Item " + canonical);
                return new ItemInfo(
                    canonical,
                    name,
                    Math.max(0L, wikiPrice),
                    Math.max(0L, gePrice),
                    comp != null ? Math.max(0, comp.getHaPrice()) : 0,
                    comp != null ? Math.max(0, comp.getPrice()) : 0,
                    stats != null ? Math.max(0, stats.getGeLimit()) : 0,
                    comp != null && comp.isMembers(),
                    comp == null || comp.isTradeable()
                );
            }
        };
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event)
    {
        String group = event.getGroup();
        if (CONFIG_GROUP.equals(group))
        {
            clientThread.invokeLater(() ->
            {
                if (client.getGameState() == GameState.LOGGED_IN)
                {
                    String accountKey = resolveAccountKey();
                    if (accountKey != null)
                    {
                        requestAccountRestore(accountKey, true);
                    }
                    writeStatus(true);
                }
            });
        }
        else if (TIMETRACKING_GROUP.equals(group)
            || SlayerConfig.GROUP_NAME.equals(group)
            || KingdomConfig.CONFIG_GROUP_NAME.equals(group))
        {
            activitiesDirty = true;
        }
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event)
    {
        GameState state = event.getGameState();
        if (state == GameState.LOGGING_IN || state == GameState.HOPPING)
        {
            loginSyncInProgress = true;
            loginSyncTicksRemaining = 2;
            tradeHiddenTicks = 0;
            lastObservedTotalLevel = -1;
            shopTradeTracker.onShopClosed();
            playerTradeTracker.reset();
        }
        else if (state == GameState.LOGIN_SCREEN || state == GameState.CONNECTION_LOST)
        {
            loginSyncInProgress = false;
            loginSyncTicksRemaining = 0;
            tradeHiddenTicks = 0;
            lastObservedTotalLevel = -1;
            shopTradeTracker.onShopClosed();
            playerTradeTracker.reset();
            writeStatus(false);
            if (state == GameState.LOGIN_SCREEN && lastCatalogExportMs == 0L)
            {
                clientThread.invokeLater(this::syncCatalogNow);
            }
        }
    }

    @Subscribe
    public void onGameTick(GameTick event)
    {
        String accountKey = resolveAccountKey();

        if (loginSyncInProgress && client.getGameState() == GameState.LOGGED_IN)
        {
            if (loginSyncTicksRemaining > 0)
            {
                loginSyncTicksRemaining--;
            }
            if (loginSyncTicksRemaining <= 0)
            {
                loginSyncInProgress = false;
                lastObservedTotalLevel = client.getTotalLevel();
                if (accountKey != null)
                {
                    requestAccountRestore(accountKey, true);
                }
                writeStatus(true);
                if (lastCatalogExportMs == 0L)
                {
                    syncCatalogNow();
                }
            }
        }

        if (shopTradeTracker.isShopOpen())
        {
            Widget shopRoot = client.getWidget(InterfaceID.Shopmain.UNIVERSE);
            if (shopRoot == null || shopRoot.isHidden())
            {
                shopTradeTracker.onShopClosed();
            }
            else
            {
                String shopTitle = readShopTitle();
                if (!shopTitle.isEmpty())
                {
                    shopTradeTracker.updateShopName(shopTitle);
                }
            }
        }

        if (playerTradeTracker.isTradeActive())
        {
            if (isTradeWidgetVisible())
            {
                tradeHiddenTicks = 0;
                String opponent = readTradeCounterparty();
                if (!opponent.isEmpty())
                {
                    playerTradeTracker.updateCounterparty(opponent);
                }
            }
            else
            {
                tradeHiddenTicks++;
                if (tradeHiddenTicks >= 3)
                {
                    playerTradeTracker.reset();
                    tradeHiddenTicks = 0;
                }
            }
        }
    }

    @Subscribe
    public void onStatChanged(StatChanged event)
    {
        if (!config.exportStats() || loginSyncInProgress || client.getGameState() != GameState.LOGGED_IN)
        {
            return;
        }
        statsDirty = true;
        int currentTotalLevel = client.getTotalLevel();
        if (lastObservedTotalLevel > 0 && currentTotalLevel > lastObservedTotalLevel)
        {
            lastObservedTotalLevel = currentTotalLevel;
            String accountKey = resolveAccountKey();
            if (accountKey != null)
            {
                statsDirty = false;
                exportStats(accountKey, resolveRsn(), System.currentTimeMillis(), false);
            }
        }
        else if (lastObservedTotalLevel <= 0 && currentTotalLevel > 0)
        {
            lastObservedTotalLevel = currentTotalLevel;
        }
    }

    @Subscribe
    public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
    {
        GrandExchangeOffer offer = event.getOffer();
        if (offer == null)
        {
            return;
        }
        if (offer.getState() == GrandExchangeOfferState.EMPTY && client.getGameState() != GameState.LOGGED_IN)
        {
            return;
        }
        String accountKey = resolveAccountKey();
        if (accountKey == null)
        {
            return;
        }
        long nowMs = System.currentTimeMillis();
        requestAccountRestore(accountKey, false);
        geOfferTracker.onOfferChanged(
            accountKey,
            resolveRsn(),
            client.getWorld(),
            event.getSlot(),
            offer.getState(),
            offer.getItemId(),
            offer.getTotalQuantity(),
            offer.getQuantitySold(),
            offer.getPrice(),
            offer.getSpent(),
            loginSyncInProgress,
            nowMs
        );
    }

    private void syncExistingGeOffers()
    {
        String accountKey = resolveAccountKey();
        if (accountKey == null)
        {
            return;
        }
        GrandExchangeOffer[] offers = client.getGrandExchangeOffers();
        if (offers == null)
        {
            return;
        }
        String rsn = resolveRsn();
        long now = System.currentTimeMillis();
        for (int slot = 0; slot < offers.length; slot++)
        {
            GrandExchangeOffer offer = offers[slot];
            if (offer == null)
            {
                continue;
            }
            geOfferTracker.onOfferChanged(
                accountKey,
                rsn,
                client.getWorld(),
                slot,
                offer.getState(),
                offer.getItemId(),
                offer.getTotalQuantity(),
                offer.getQuantitySold(),
                offer.getPrice(),
                offer.getSpent(),
                true,
                now
            );
        }
    }

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event)
    {
        int groupId = event.getGroupId();
        if (groupId == InterfaceID.SHOPMAIN)
        {
            Map<Integer, Long> inv = snapshotContainer(InventoryID.INV);
            shopTradeTracker.onShopOpened(readShopTitle(), inv);
        }
        else if (groupId == InterfaceID.TRADEMAIN)
        {
            tradeHiddenTicks = 0;
            playerTradeTracker.onTradeOpened(readTradeCounterparty());
        }
        else if (groupId == InterfaceID.TRADECONFIRM)
        {
            tradeHiddenTicks = 0;
            playerTradeTracker.onTradeConfirmOpened(readTradeCounterparty());
        }
    }

    @Subscribe
    public void onWidgetClosed(WidgetClosed event)
    {
        int groupId = event.getGroupId();
        if (groupId == InterfaceID.SHOPMAIN)
        {
            shopTradeTracker.onShopClosed();
        }
        else if ((groupId == InterfaceID.BANKMAIN || groupId == InterfaceID.SEED_VAULT) && config.exportContainers())
        {
            String accountKey = resolveAccountKey();
            if (accountKey != null && restoredAccounts.contains(accountKey))
            {
                captureAndFlushContainers(accountKey, resolveRsn(), client.getWorld(), System.currentTimeMillis());
            }
        }
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event)
    {
        int containerId = event.getContainerId();
        ItemContainer container = event.getItemContainer();
        String accountKey = resolveAccountKey();
        long nowMs = System.currentTimeMillis();

        if (containerId == InventoryID.INV && shopTradeTracker.isShopOpen() && accountKey != null)
        {
            shopTradeTracker.onInventoryChanged(
                accountKey,
                resolveRsn(),
                client.getWorld(),
                snapshotContainer(container),
                nowMs
            );
        }
        else if (containerId == InventoryID.TRADEOFFER)
        {
            playerTradeTracker.updateMyOffer(snapshotContainer(container));
            String opponent = readTradeCounterparty();
            if (!opponent.isEmpty())
            {
                playerTradeTracker.updateCounterparty(opponent);
            }
        }
        else if (containerId == TRADE_OTHER_CONTAINER_ID)
        {
            playerTradeTracker.updateOtherOffer(snapshotContainer(container));
            String opponent = readTradeCounterparty();
            if (!opponent.isEmpty())
            {
                playerTradeTracker.updateCounterparty(opponent);
            }
        }

        if (config.exportContainers() && accountKey != null && container != null)
        {
            if (containerId == InventoryID.BANK)
            {
                requestAccountRestore(accountKey, false);
                containerTracker.updateContainer(
                    accountKey,
                    resolveRsn(),
                    client.getWorld(),
                    ContainerSnapshotTracker.ContainerKind.BANK,
                    container.getItems(),
                    nowMs
                );
            }
            else if (containerId == InventoryID.SEED_VAULT)
            {
                requestAccountRestore(accountKey, false);
                containerTracker.updateContainer(
                    accountKey,
                    resolveRsn(),
                    client.getWorld(),
                    ContainerSnapshotTracker.ContainerKind.SEED_VAULT,
                    container.getItems(),
                    nowMs
                );
            }
        }
    }

    @Subscribe
    public void onLootReceived(LootReceived event)
    {
        if (!config.exportLoot() || event == null)
        {
            return;
        }
        String accountKey = resolveAccountKey();
        if (accountKey == null)
        {
            return;
        }
        String type = event.getType() != null ? event.getType().name() : "UNKNOWN";
        lootDropTracker.recordLoot(
            accountKey,
            resolveRsn(),
            client.getWorld(),
            event.getName(),
            event.getCombatLevel(),
            type,
            event.getAmount(),
            event.getItems(),
            System.currentTimeMillis()
        );
    }

    @Subscribe
    public void onNpcLootReceived(NpcLootReceived event)
    {
        if (!config.exportLoot() || event == null)
        {
            return;
        }
        String accountKey = resolveAccountKey();
        if (accountKey == null)
        {
            return;
        }
        NPC npc = event.getNpc();
        lootDropTracker.recordLoot(
            accountKey,
            resolveRsn(),
            client.getWorld(),
            npc != null ? npc.getName() : "NPC",
            npc != null ? npc.getCombatLevel() : 0,
            "NPC",
            1,
            event.getItems(),
            System.currentTimeMillis()
        );
    }

    @Subscribe
    public void onPlayerLootReceived(PlayerLootReceived event)
    {
        if (!config.exportLoot() || event == null)
        {
            return;
        }
        String accountKey = resolveAccountKey();
        if (accountKey == null)
        {
            return;
        }
        Player player = event.getPlayer();
        lootDropTracker.recordLoot(
            accountKey,
            resolveRsn(),
            client.getWorld(),
            player != null ? player.getName() : "Player",
            player != null ? player.getCombatLevel() : 0,
            "PLAYER",
            1,
            event.getItems(),
            System.currentTimeMillis()
        );
    }

    @Subscribe
    public void onChatMessage(ChatMessage event)
    {
        ChatMessageType type = event.getType();
        if (type != ChatMessageType.TRADE && type != ChatMessageType.GAMEMESSAGE)
        {
            return;
        }
        String msg = event.getMessage();
        if (msg == null)
        {
            return;
        }
        String clean = msg.replaceAll("<[^>]*>", "").trim();
        if ("Accepted trade.".equalsIgnoreCase(clean))
        {
            tradeHiddenTicks = 0;
            String accountKey = resolveAccountKey();
            if (accountKey != null)
            {
                playerTradeTracker.onTradeAccepted(
                    accountKey,
                    resolveRsn(),
                    client.getWorld(),
                    System.currentTimeMillis()
                );
            }
        }
        else if (clean.toLowerCase().contains("declined trade"))
        {
            tradeHiddenTicks = 0;
            playerTradeTracker.onTradeCancelled();
        }
    }

    @Subscribe
    public void onVarbitChanged(VarbitChanged event)
    {
        int varpId = event.getVarpId();
        int varbitId = event.getVarbitId();

        if (config.autoFocusGeOffer() && varpId == VarPlayerID.TRADINGPOST_SEARCH)
        {
            int rawId = event.getValue();
            if (rawId <= 0)
            {
                lastGeFocusedItemId = -1;
            }
            else
            {
                int canonicalId = itemManager.canonicalize(rawId);
                if (canonicalId != lastGeFocusedItemId)
                {
                    lastGeFocusedItemId = canonicalId;
                    emitFocusItem(canonicalId, "ge_offer");
                }
            }
        }

        if (config.exportProgression() && varpId == VarPlayerID.QP)
        {
            progressionDirty = true;
        }

        if (config.exportActivities() && isActivityVar(varpId, varbitId))
        {
            if (isPvpArenaVar(varpId, varbitId) && !loginSyncInProgress && client.getGameState() == GameState.LOGGED_IN)
            {
                String accountKey = resolveAccountKey();
                if (accountKey != null && restoredAccounts.contains(accountKey))
                {
                    activitiesDirty = false;
                    exportActivities(accountKey, resolveRsn(), System.currentTimeMillis(), false);
                }
                else
                {
                    activitiesDirty = true;
                }
            }
            else
            {
                activitiesDirty = true;
            }
        }
    }

    private static boolean isPvpArenaVar(int varpId, int varbitId)
    {
        return varpId == VarPlayerID.PVPRANK
            || varbitId == VarbitID.PVPA_POINTS_CURRENCY
            || varbitId == VarbitID.PVPA_RANK_POINTS;
    }

    private static boolean isActivityVar(int varpId, int varbitId)
    {
        return varpId == VarPlayerID.SLAYER_COUNT
            || varpId == VarPlayerID.SLAYER_COUNT_ORIGINAL
            || varpId == VarPlayerID.SLAYER_TARGET
            || varpId == VarPlayerID.SLAYER_AREA
            || varpId == VarPlayerID.SLAYER_MORTIMER_TASKS_COMPLETED
            || varpId == VarPlayerID.BIRDHOUSE_TRANSMIT_A
            || varpId == VarPlayerID.BIRDHOUSE_TRANSMIT_B
            || varpId == VarPlayerID.BIRDHOUSE_TRANSMIT_C
            || varpId == VarPlayerID.BIRDHOUSE_TRANSMIT_D
            || varbitId == VarbitID.SLAYER_MASTER
            || varbitId == VarbitID.SLAYER_POINTS
            || varbitId == VarbitID.SLAYER_TASKS_COMPLETED
            || varbitId == VarbitID.SLAYER_WILDERNESS_TASKS_COMPLETED
            || varbitId == VarbitID.SLAYER_TARGET_BOSSID
            || varbitId == VarbitID.SLAYER_MODIFIER_ID
            || varbitId == VarbitID.MISC_COFFERS
            || varbitId == VarbitID.MISC_APPROVAL
            || varbitId == VarbitID.TOG_COUNTDOWN
            || isPvpArenaVar(varpId, varbitId);
    }

    @Subscribe
    public void onMenuEntryAdded(MenuEntryAdded event)
    {
        if (!config.enableMenuPriceCheck())
        {
            return;
        }
        if (!"Examine".equals(event.getOption()))
        {
            return;
        }
        MenuAction action = MenuAction.of(event.getType());
        if (action != MenuAction.CC_OP
            && action != MenuAction.CC_OP_LOW_PRIORITY
            && action != MenuAction.EXAMINE_ITEM_GROUND)
        {
            return;
        }

        int itemId = resolveMenuItemId(event, action);
        if (itemId <= 0)
        {
            return;
        }
        int canonicalId = itemManager.canonicalize(itemId);
        ItemComposition comp = itemManager.getItemComposition(canonicalId);
        if (comp == null || !comp.isTradeable())
        {
            return;
        }

        client.getMenu().createMenuEntry(-1)
            .setOption("Export Item Focus")
            .setTarget(event.getTarget())
            .setType(MenuAction.RUNELITE)
            .onClick(e -> clientThread.invokeLater(() -> emitFocusItem(canonicalId, "menu_action")));
    }

    private int resolveMenuItemId(MenuEntryAdded event, MenuAction action)
    {
        if (action == MenuAction.EXAMINE_ITEM_GROUND)
        {
            return event.getIdentifier();
        }
        int direct = event.getItemId();
        if (direct > 0)
        {
            return direct;
        }
        Widget widget = client.getWidget(event.getActionParam1());
        if (widget == null)
        {
            return -1;
        }
        int childIdx = event.getActionParam0();
        if (childIdx >= 0)
        {
            Widget child = widget.getChild(childIdx);
            if (child != null && child.getItemId() > 0)
            {
                return child.getItemId();
            }
        }
        return widget.getItemId();
    }

    private void emitFocusItem(int canonicalId, String triggerSource)
    {
        ItemComposition comp = itemManager.getItemComposition(canonicalId);
        if (comp == null)
        {
            return;
        }
        ItemStats stats = itemManager.getItemStats(canonicalId);
        long wikiPrice = itemManager.getItemPriceWithSource(canonicalId, true);
        long gePrice = itemManager.getItemPriceWithSource(canonicalId, false);
        ExportProtocol.FocusItemSignal signal = ExportProtocol.FocusItemSignal.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .triggeredAtMs(System.currentTimeMillis())
            .triggerSource(triggerSource)
            .itemId(canonicalId)
            .itemName(comp.getName() != null ? comp.getName() : ("Item " + canonicalId))
            .wikiPrice(Math.max(0L, wikiPrice))
            .gePrice(Math.max(0L, gePrice))
            .haPrice(Math.max(0, comp.getHaPrice()))
            .geLimit(stats != null ? Math.max(0, stats.getGeLimit()) : 0)
            .build();
        enqueueIo(() -> fileWriter.writeFocusItem(signal));
    }

    private void scheduledMaintenance()
    {
        clientThread.invokeLater(() ->
        {
            if (!acceptingIo)
            {
                return;
            }
            GameState state = client.getGameState();
            long now = System.currentTimeMillis();
            if (state == GameState.LOGGED_IN)
            {
                long intervalMs = Math.max(1, config.catalogSyncMinutes()) * 60_000L;
                if (lastCatalogExportMs == 0L || now - lastCatalogExportMs >= intervalMs)
                {
                    syncCatalogNow();
                }

                String accountKey = resolveAccountKey();
                if (accountKey != null && restoredAccounts.contains(accountKey))
                {
                    String rsn = resolveRsn();
                    if (statsDirty && config.exportStats())
                    {
                        statsDirty = false;
                        exportStats(accountKey, rsn, now, false);
                    }
                    if (progressionDirty && config.exportProgression())
                    {
                        progressionDirty = false;
                        exportProgression(accountKey, rsn, now, false);
                    }
                    if (activitiesDirty && config.exportActivities())
                    {
                        activitiesDirty = false;
                        exportActivities(accountKey, rsn, now, false);
                    }
                    if (config.exportGeLimits())
                    {
                        geBuyLimitTracker.pruneAndPublishIfChanged(accountKey, rsn, now);
                    }
                }
            }
            else if (state == GameState.LOGIN_SCREEN && lastCatalogExportMs == 0L)
            {
                syncCatalogNow();
            }
        });
    }

    private void syncAllSnapshotsNow(boolean force)
    {
        String accountKey = resolveAccountKey();
        if (accountKey == null || client.getGameState() != GameState.LOGGED_IN)
        {
            return;
        }
        long nowMs = System.currentTimeMillis();
        String rsn = resolveRsn();
        int world = client.getWorld();

        if (config.exportContainers() && restoredAccounts.contains(accountKey))
        {
            captureAndFlushContainers(accountKey, rsn, world, nowMs);
        }
        if (config.exportStats())
        {
            statsDirty = false;
            exportStats(accountKey, rsn, nowMs, force);
        }
        if (config.exportProgression())
        {
            progressionDirty = false;
            exportProgression(accountKey, rsn, nowMs, force);
        }
        if (config.exportActivities() && restoredAccounts.contains(accountKey))
        {
            activitiesDirty = false;
            exportActivities(accountKey, rsn, nowMs, force);
        }
        if (config.exportGeLimits() && restoredAccounts.contains(accountKey))
        {
            geBuyLimitTracker.pruneAndPublishIfChanged(accountKey, rsn, nowMs);
        }
    }

    private void captureAndFlushContainers(String accountKey, String rsn, int world, long nowMs)
    {
        ItemContainer inv = client.getItemContainer(InventoryID.INV);
        if (inv != null)
        {
            containerTracker.updateContainer(accountKey, rsn, world, ContainerSnapshotTracker.ContainerKind.INVENTORY, inv.getItems(), nowMs);
        }
        ItemContainer worn = client.getItemContainer(InventoryID.WORN);
        if (worn != null)
        {
            containerTracker.updateContainer(accountKey, rsn, world, ContainerSnapshotTracker.ContainerKind.EQUIPMENT, worn.getItems(), nowMs);
        }
        ItemContainer bank = client.getItemContainer(InventoryID.BANK);
        if (bank != null)
        {
            containerTracker.updateContainer(accountKey, rsn, world, ContainerSnapshotTracker.ContainerKind.BANK, bank.getItems(), nowMs);
        }
        ItemContainer seedVault = client.getItemContainer(InventoryID.SEED_VAULT);
        if (seedVault != null)
        {
            containerTracker.updateContainer(accountKey, rsn, world, ContainerSnapshotTracker.ContainerKind.SEED_VAULT, seedVault.getItems(), nowMs);
        }
        containerTracker.flushIfDirty(accountKey, nowMs);
    }

    private void exportStats(String accountKey, String rsn, long nowMs, boolean force)
    {
        ExportProtocol.PlayerStatsSnapshot snap = playerStatsExporter.captureIfChanged(client, accountKey, rsn, nowMs, force);
        if (snap != null)
        {
            enqueueIo(() -> fileWriter.writeStats(accountKey, snap));
        }
    }

    private void exportProgression(String accountKey, String rsn, long nowMs, boolean force)
    {
        ExportProtocol.ProgressionSnapshot snap = progressionExporter.captureIfChanged(client, accountKey, rsn, nowMs, force);
        if (snap != null)
        {
            enqueueIo(() -> fileWriter.writeProgression(accountKey, snap));
        }
    }

    private void exportActivities(String accountKey, String rsn, long nowMs, boolean force)
    {
        ExportProtocol.ActivitiesSnapshot snap = activitiesExporter.captureIfChanged(client, configManager, accountKey, rsn, nowMs, force);
        if (snap != null)
        {
            enqueueIo(() -> fileWriter.writeActivities(accountKey, snap));
        }
    }

    private void syncCatalogNow()
    {
        long now = System.currentTimeMillis();
        ExportProtocol.CatalogSnapshot snapshot = catalogExporter.buildSnapshot(now);
        if (snapshot.getItems() == null || snapshot.getItems().isEmpty())
        {
            return;
        }
        lastCatalogExportMs = now;
        enqueueIo(() -> fileWriter.writeCatalog(snapshot));
        log.debug("Exported {} catalog items to Exporterr directory", snapshot.getItems().size());
    }

    private List<String> buildEnabledStreamsList()
    {
        List<String> streams = new ArrayList<>();
        streams.add("trades");
        streams.add("catalog");
        if (config.exportContainers()) streams.add("containers");
        if (config.exportLoot()) streams.add("loot");
        if (config.exportStats()) streams.add("stats");
        if (config.exportProgression()) streams.add("progression");
        if (config.exportActivities()) streams.add("activities");
        if (config.exportGeLimits()) streams.add("ge_limits");
        return streams;
    }

    private void writeStatus(boolean loggedIn)
    {
        ExportProtocol.ExportStatus status = ExportProtocol.ExportStatus.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .pluginVersion(ExportProtocol.PLUGIN_VERSION)
            .loggedIn(loggedIn)
            .accountKey(loggedIn ? resolveAccountKey() : null)
            .rsn(loggedIn ? resolveRsn() : null)
            .world(loggedIn ? client.getWorld() : 0)
            .lastHeartbeatMs(System.currentTimeMillis())
            .enabledStreams(buildEnabledStreamsList())
            .build();
        enqueueIo(() -> fileWriter.writeStatus(status));
    }

    private void enqueueIo(Runnable task)
    {
        if (!acceptingIo || executor == null)
        {
            return;
        }
        boolean scheduleWorker = false;
        synchronized (ioQueueLock)
        {
            ioQueue.addLast(task);
            if (!ioWorkerScheduled)
            {
                ioWorkerScheduled = true;
                scheduleWorker = true;
            }
        }
        if (scheduleWorker)
        {
            executor.execute(this::drainIoQueue);
        }
    }

    private void drainIoQueue()
    {
        while (true)
        {
            Runnable next;
            synchronized (ioQueueLock)
            {
                next = ioQueue.pollFirst();
                if (next == null)
                {
                    ioWorkerScheduled = false;
                    return;
                }
            }
            try
            {
                next.run();
            }
            catch (Exception ex)
            {
                log.warn("Exporterr background I/O task failed", ex);
            }
        }
    }

    private Map<Integer, Long> snapshotContainer(int containerId)
    {
        return snapshotContainer(client.getItemContainer(containerId));
    }

    private Map<Integer, Long> snapshotContainer(ItemContainer container)
    {
        Map<Integer, Long> counts = new HashMap<>();
        if (container == null)
        {
            return counts;
        }
        for (Item item : container.getItems())
        {
            if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
            {
                continue;
            }
            int canonical = itemManager.canonicalize(item.getId());
            counts.merge(canonical, (long) item.getQuantity(), Long::sum);
        }
        return counts;
    }

    private String readShopTitle()
    {
        Widget frame = client.getWidget(InterfaceID.Shopmain.FRAME);
        if (frame == null)
        {
            return "";
        }
        Widget titleChild = frame.getChild(1);
        if (titleChild != null && titleChild.getText() != null)
        {
            String text = titleChild.getText().trim();
            if (text.length() > 1)
            {
                return text;
            }
        }
        return "";
    }

    private boolean isTradeWidgetVisible()
    {
        Widget main = client.getWidget(InterfaceID.Trademain.WHOLESCREEN);
        if (main != null && !main.isHidden())
        {
            return true;
        }
        Widget confirm = client.getWidget(InterfaceID.Tradeconfirm.UNIVERSE);
        return confirm != null && !confirm.isHidden();
    }

    private String readTradeCounterparty()
    {
        Widget confirmOpponent = client.getWidget(InterfaceID.Tradeconfirm.TRADEOPPONENT);
        if (confirmOpponent != null && !confirmOpponent.isHidden() && confirmOpponent.getText() != null && !confirmOpponent.getText().isBlank())
        {
            return confirmOpponent.getText();
        }
        Widget mainTitle = client.getWidget(InterfaceID.Trademain.TITLE);
        if (mainTitle != null && !mainTitle.isHidden() && mainTitle.getText() != null && !mainTitle.getText().isBlank())
        {
            return mainTitle.getText();
        }
        return "";
    }

    private String resolveAccountKey()
    {
        String profileKey = configManager.getRSProfileKey();
        if (profileKey != null && !profileKey.isBlank())
        {
            return profileKey;
        }
        String rsn = resolveRsn();
        if (rsn != null && !rsn.isBlank())
        {
            return "rsn:" + rsn.toLowerCase();
        }
        return null;
    }

    private String resolveRsn()
    {
        Player local = client.getLocalPlayer();
        if (local != null && local.getName() != null && !local.getName().isBlank())
        {
            return local.getName().replace('\u00A0', ' ').trim();
        }
        String configured = configManager.getRSProfileConfiguration(
            ConfigManager.RSPROFILE_GROUP,
            ConfigManager.RSPROFILE_DISPLAY_NAME
        );
        if (configured != null && !configured.isBlank())
        {
            return configured.replace('\u00A0', ' ').trim();
        }
        return "Unknown";
    }
}

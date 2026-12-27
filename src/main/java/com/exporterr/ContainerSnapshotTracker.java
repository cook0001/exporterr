package com.exporterr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.Item;
import net.runelite.api.gameval.ItemID;

public class ContainerSnapshotTracker
{
    public enum ContainerKind
    {
        INVENTORY,
        EQUIPMENT,
        BANK,
        SEED_VAULT
    }

    private static class AccountContainers
    {
        String rsn;
        int world;
        long inventoryUpdatedAtMs;
        long equipmentUpdatedAtMs;
        long bankUpdatedAtMs;
        long seedVaultUpdatedAtMs;
        List<ExportProtocol.ContainerItemEntry> inventory = new ArrayList<>();
        List<ExportProtocol.ContainerItemEntry> equipment = new ArrayList<>();
        List<ExportProtocol.ContainerItemEntry> bank = new ArrayList<>();
        List<ExportProtocol.ContainerItemEntry> seedVault = new ArrayList<>();
        boolean dirty;
    }

    private static final Map<Integer, String> EQUIPMENT_SLOT_NAMES = buildEquipmentSlotNames();

    private final ItemLookup itemLookup;
    private final BiConsumer<String, ExportProtocol.ContainersSnapshot> snapshotSink;
    private final Map<String, AccountContainers> byAccount = new HashMap<>();

    public ContainerSnapshotTracker(
        ItemLookup itemLookup,
        BiConsumer<String, ExportProtocol.ContainersSnapshot> snapshotSink
    )
    {
        this.itemLookup = itemLookup;
        this.snapshotSink = snapshotSink;
    }

    public void restoreFromSnapshot(String accountKey, ExportProtocol.ContainersSnapshot snapshot)
    {
        if (accountKey == null || accountKey.isEmpty() || snapshot == null)
        {
            return;
        }
        AccountContainers state = byAccount.computeIfAbsent(accountKey, k -> new AccountContainers());
        if (state.rsn == null || state.rsn.isEmpty())
        {
            state.rsn = snapshot.getRsn();
        }
        if (state.world == 0)
        {
            state.world = snapshot.getWorld();
        }
        if (state.inventoryUpdatedAtMs == 0L && snapshot.getInventory() != null)
        {
            state.inventory = new ArrayList<>(snapshot.getInventory());
            state.inventoryUpdatedAtMs = snapshot.getInventoryUpdatedAtMs();
        }
        if (state.equipmentUpdatedAtMs == 0L && snapshot.getEquipment() != null)
        {
            state.equipment = new ArrayList<>(snapshot.getEquipment());
            state.equipmentUpdatedAtMs = snapshot.getEquipmentUpdatedAtMs();
        }
        if (state.bankUpdatedAtMs == 0L && snapshot.getBank() != null)
        {
            state.bank = new ArrayList<>(snapshot.getBank());
            state.bankUpdatedAtMs = snapshot.getBankUpdatedAtMs();
        }
        if (state.seedVaultUpdatedAtMs == 0L && snapshot.getSeedVault() != null)
        {
            state.seedVault = new ArrayList<>(snapshot.getSeedVault());
            state.seedVaultUpdatedAtMs = snapshot.getSeedVaultUpdatedAtMs();
        }
    }

    public void updateContainer(
        String accountKey,
        String rsn,
        int world,
        ContainerKind kind,
        Item[] rawItems,
        long nowMs
    )
    {
        if (accountKey == null || accountKey.isEmpty())
        {
            return;
        }
        AccountContainers state = byAccount.computeIfAbsent(accountKey, k -> new AccountContainers());
        List<ExportProtocol.ContainerItemEntry> entries = convertItems(rawItems, kind);

        switch (kind)
        {
            case INVENTORY:
                if (!entries.equals(state.inventory) || state.inventoryUpdatedAtMs == 0L)
                {
                    state.inventory = entries;
                    state.inventoryUpdatedAtMs = nowMs;
                    state.dirty = true;
                }
                break;
            case EQUIPMENT:
                if (!entries.equals(state.equipment) || state.equipmentUpdatedAtMs == 0L)
                {
                    state.equipment = entries;
                    state.equipmentUpdatedAtMs = nowMs;
                    state.dirty = true;
                }
                break;
            case BANK:
                if (!entries.equals(state.bank) || state.bankUpdatedAtMs == 0L)
                {
                    state.bank = entries;
                    state.bankUpdatedAtMs = nowMs;
                    state.dirty = true;
                }
                break;
            case SEED_VAULT:
                if (!entries.equals(state.seedVault) || state.seedVaultUpdatedAtMs == 0L)
                {
                    state.seedVault = entries;
                    state.seedVaultUpdatedAtMs = nowMs;
                    state.dirty = true;
                }
                break;
        }

        state.rsn = rsn;
        state.world = world;
    }

    public void flushIfDirty(String accountKey, long nowMs)
    {
        if (accountKey == null || accountKey.isEmpty())
        {
            return;
        }
        AccountContainers state = byAccount.get(accountKey);
        if (state == null || !state.dirty)
        {
            return;
        }
        state.dirty = false;

        long invTotal = sumWikiValue(state.inventory);
        long eqTotal = sumWikiValue(state.equipment);
        long bankTotal = sumWikiValue(state.bank);
        long seedTotal = sumWikiValue(state.seedVault);

        ExportProtocol.ContainersSnapshot snapshot = ExportProtocol.ContainersSnapshot.builder()
            .schemaVersion(ExportProtocol.SCHEMA_VERSION)
            .updatedAtMs(nowMs)
            .accountKey(accountKey)
            .rsn(state.rsn)
            .world(state.world)
            .inventoryUpdatedAtMs(state.inventoryUpdatedAtMs)
            .equipmentUpdatedAtMs(state.equipmentUpdatedAtMs)
            .bankUpdatedAtMs(state.bankUpdatedAtMs)
            .seedVaultUpdatedAtMs(state.seedVaultUpdatedAtMs)
            .inventoryTotalWikiGp(invTotal)
            .equipmentTotalWikiGp(eqTotal)
            .bankTotalWikiGp(bankTotal)
            .seedVaultTotalWikiGp(seedTotal)
            .combinedNetWorthWikiGp(invTotal + eqTotal + bankTotal + seedTotal)
            .inventory(new ArrayList<>(state.inventory))
            .equipment(new ArrayList<>(state.equipment))
            .bank(new ArrayList<>(state.bank))
            .seedVault(new ArrayList<>(state.seedVault))
            .build();

        snapshotSink.accept(accountKey, snapshot);
    }

    private List<ExportProtocol.ContainerItemEntry> convertItems(Item[] rawItems, ContainerKind kind)
    {
        boolean isEquipment = kind == ContainerKind.EQUIPMENT;
        boolean skipPlaceholders = kind == ContainerKind.BANK;
        List<ExportProtocol.ContainerItemEntry> list = new ArrayList<>();
        if (rawItems == null)
        {
            return list;
        }
        for (int slot = 0; slot < rawItems.length; slot++)
        {
            Item item = rawItems[slot];
            if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
            {
                continue;
            }
            int rawId = item.getId();
            if (skipPlaceholders && itemLookup.isPlaceholder(rawId))
            {
                continue;
            }
            int canonicalId = itemLookup.canonicalize(rawId);
            int qty = item.getQuantity();

            long unitWiki;
            long unitGe;
            int unitHa;
            String name;
            if (canonicalId == ItemID.COINS)
            {
                name = "Coins";
                unitWiki = 1L;
                unitGe = 1L;
                unitHa = 0;
            }
            else if (canonicalId == ItemID.PLATINUM)
            {
                name = "Platinum token";
                unitWiki = 1000L;
                unitGe = 1000L;
                unitHa = 0;
            }
            else
            {
                ItemLookup.ItemInfo info = itemLookup.lookup(canonicalId);
                name = info != null ? info.getName() : ("Item " + canonicalId);
                unitWiki = info != null ? info.getWikiPrice() : 0L;
                unitGe = info != null ? info.getGePrice() : 0L;
                unitHa = info != null ? info.getHaPrice() : 0;
            }

            long effectiveWiki = unitWiki > 0L ? unitWiki : unitGe;
            list.add(ExportProtocol.ContainerItemEntry.builder()
                .slot(slot)
                .equipmentSlot(isEquipment ? EQUIPMENT_SLOT_NAMES.get(slot) : null)
                .rawItemId(rawId)
                .itemId(canonicalId)
                .name(name)
                .quantity(qty)
                .unitWikiPrice(effectiveWiki)
                .unitGePrice(unitGe)
                .unitHaPrice(unitHa)
                .totalWikiValue(effectiveWiki * (long) qty)
                .totalGeValue(unitGe * (long) qty)
                .build());
        }
        return list;
    }

    private static long sumWikiValue(List<ExportProtocol.ContainerItemEntry> entries)
    {
        long sum = 0L;
        for (ExportProtocol.ContainerItemEntry entry : entries)
        {
            sum += entry.getTotalWikiValue();
        }
        return sum;
    }

    private static Map<Integer, String> buildEquipmentSlotNames()
    {
        Map<Integer, String> map = new HashMap<>();
        for (EquipmentInventorySlot slot : EquipmentInventorySlot.values())
        {
            map.put(slot.getSlotIdx(), slot.name());
        }
        return map;
    }
}

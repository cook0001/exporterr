package com.exporterr;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.Filepath;

@Slf4j
public class ExportFileWriter
{
    public static final String STATUS_FILE = "status.json";
    public static final String CATALOG_FILE = "catalog.json";
    public static final String ACTIVE_OFFERS_FILE = "active-offers.json";
    public static final String GE_SLOT_STATE_FILE = "ge-slot-state.json";
    public static final String FOCUS_ITEM_FILE = "focus-item.json";

    public static final String EVENTS_DIR = "events";
    public static final String TRADES_LOG_FILE = "trades.jsonl";
    public static final String LOOT_LOG_FILE = "loot.jsonl";

    public static final String CONTAINERS_DIR = "containers";
    public static final String STATS_DIR = "stats";
    public static final String PROGRESSION_DIR = "progression";
    public static final String ACTIVITIES_DIR = "activities";
    public static final String GE_LIMITS_DIR = "ge-limits";

    private final Filepath baseDir;
    private final Gson compactGson;
    private final Gson prettyGson;
    private final Object writeLock = new Object();

    public ExportFileWriter(Filepath baseDir, Gson baseGson)
    {
        this.baseDir = baseDir;
        this.compactGson = baseGson.newBuilder().disableHtmlEscaping().create();
        this.prettyGson = baseGson.newBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    }

    public Filepath getBaseDir()
    {
        return baseDir;
    }

    public void ensureDirectories() throws IOException
    {
        baseDir.createDirectories();
        baseDir.joinSegment(EVENTS_DIR).createDirectories();
        baseDir.joinSegment(CONTAINERS_DIR).createDirectories();
        baseDir.joinSegment(STATS_DIR).createDirectories();
        baseDir.joinSegment(PROGRESSION_DIR).createDirectories();
        baseDir.joinSegment(ACTIVITIES_DIR).createDirectories();
        baseDir.joinSegment(GE_LIMITS_DIR).createDirectories();
    }

    public void appendTradeEvent(ExportProtocol.TradeEvent event)
    {
        appendJsonLine(TRADES_LOG_FILE, event);
    }

    public void appendLootEvent(ExportProtocol.LootDropEvent event)
    {
        appendJsonLine(LOOT_LOG_FILE, event);
    }

    public void writeStatus(ExportProtocol.ExportStatus status)
    {
        writeSnapshotAtomically(baseDir.joinSegment(STATUS_FILE), status, true);
    }

    public void writeCatalog(ExportProtocol.CatalogSnapshot snapshot)
    {
        writeSnapshotAtomically(baseDir.joinSegment(CATALOG_FILE), snapshot, false);
    }

    public void writeActiveOffers(ExportProtocol.ActiveOffersSnapshot snapshot)
    {
        writeSnapshotAtomically(baseDir.joinSegment(ACTIVE_OFFERS_FILE), snapshot, true);
    }

    public void writeGeSlotStates(ExportProtocol.GeSlotStateSnapshot snapshot)
    {
        writeSnapshotAtomically(baseDir.joinSegment(GE_SLOT_STATE_FILE), snapshot, false);
    }

    public void writeFocusItem(ExportProtocol.FocusItemSignal signal)
    {
        writeSnapshotAtomically(baseDir.joinSegment(FOCUS_ITEM_FILE), signal, true);
    }

    public void writeContainers(String accountKey, ExportProtocol.ContainersSnapshot snapshot)
    {
        writeSnapshotAtomically(accountScopedPath(CONTAINERS_DIR, accountKey), snapshot, false);
    }

    public Optional<ExportProtocol.ContainersSnapshot> readContainers(String accountKey)
    {
        return readJson(accountScopedPath(CONTAINERS_DIR, accountKey), ExportProtocol.ContainersSnapshot.class);
    }

    public void writeStats(String accountKey, ExportProtocol.PlayerStatsSnapshot snapshot)
    {
        writeSnapshotAtomically(accountScopedPath(STATS_DIR, accountKey), snapshot, true);
    }

    public void writeProgression(String accountKey, ExportProtocol.ProgressionSnapshot snapshot)
    {
        writeSnapshotAtomically(accountScopedPath(PROGRESSION_DIR, accountKey), snapshot, false);
    }

    public void writeActivities(String accountKey, ExportProtocol.ActivitiesSnapshot snapshot)
    {
        writeSnapshotAtomically(accountScopedPath(ACTIVITIES_DIR, accountKey), snapshot, true);
    }

    public Optional<ExportProtocol.ActivitiesSnapshot> readActivities(String accountKey)
    {
        return readJson(accountScopedPath(ACTIVITIES_DIR, accountKey), ExportProtocol.ActivitiesSnapshot.class);
    }

    public void writeGeLimits(String accountKey, ExportProtocol.GeLimitsSnapshot snapshot)
    {
        writeSnapshotAtomically(accountScopedPath(GE_LIMITS_DIR, accountKey), snapshot, true);
    }

    public Optional<ExportProtocol.GeLimitsSnapshot> readGeLimits(String accountKey)
    {
        return readJson(accountScopedPath(GE_LIMITS_DIR, accountKey), ExportProtocol.GeLimitsSnapshot.class);
    }

    public Optional<ExportProtocol.GeSlotStateSnapshot> readGeSlotStates()
    {
        return readJson(baseDir.joinSegment(GE_SLOT_STATE_FILE), ExportProtocol.GeSlotStateSnapshot.class);
    }

    public Optional<ExportProtocol.ActiveOffersSnapshot> readActiveOffers()
    {
        return readJson(baseDir.joinSegment(ACTIVE_OFFERS_FILE), ExportProtocol.ActiveOffersSnapshot.class);
    }

    public static String sanitizeAccountKey(String accountKey)
    {
        if (accountKey == null || accountKey.isBlank())
        {
            return "unknown";
        }
        String sanitized = accountKey.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (".".equals(sanitized) || "..".equals(sanitized))
        {
            return "unknown";
        }
        return sanitized;
    }

    private Filepath accountScopedPath(String subdir, String accountKey)
    {
        return baseDir.join(subdir, sanitizeAccountKey(accountKey) + ".json");
    }

    private void appendJsonLine(String logFileName, Object payload)
    {
        synchronized (writeLock)
        {
            try
            {
                ensureDirectories();
                Filepath logFile = baseDir.join(EVENTS_DIR, logFileName);
                String line = compactGson.toJson(payload) + "\n";
                logFile.write(
                    line,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND
                );
            }
            catch (IOException ex)
            {
                log.warn("Failed to append event to {}", logFileName, ex);
            }
        }
    }

    private <T> Optional<T> readJson(Filepath file, Class<T> type)
    {
        synchronized (writeLock)
        {
            if (!file.exists())
            {
                return Optional.empty();
            }
            try (Reader reader = file.openReader())
            {
                return Optional.ofNullable(compactGson.fromJson(reader, type));
            }
            catch (Exception ex)
            {
                log.debug("Could not read snapshot {}", file.getFileName(), ex);
                return Optional.empty();
            }
        }
    }

    private void writeSnapshotAtomically(Filepath target, Object payload, boolean pretty)
    {
        synchronized (writeLock)
        {
            try
            {
                Filepath parent = target.getParent();
                if (parent != null)
                {
                    parent.createDirectories();
                }
                String tmpName = target.getFileName() + ".tmp";
                Filepath tmp = parent != null ? parent.joinSegment(tmpName) : baseDir.joinSegment(tmpName);
                String json = (pretty ? prettyGson : compactGson).toJson(payload);
                tmp.write(
                    json,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                );
                try
                {
                    tmp.moveTo(target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                catch (AtomicMoveNotSupportedException ex)
                {
                    tmp.moveTo(target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            catch (IOException ex)
            {
                log.warn("Failed to write export snapshot {}", target.getFileName(), ex);
            }
        }
    }
}

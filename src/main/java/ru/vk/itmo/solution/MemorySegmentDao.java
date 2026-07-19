package ru.vk.itmo.solution;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import ru.vk.itmo.Config;
import ru.vk.itmo.Dao;
import ru.vk.itmo.Entry;

public class MemorySegmentDao implements Dao<MemorySegment, Entry<MemorySegment>> {
    private static final Logger logger = Logger.getLogger(MemorySegmentDao.class.getName());

    private ConcurrentNavigableMap<MemorySegment, Entry<MemorySegment>> inMemoryStorage = Utils.newConcurrentMap();

    private ConcurrentNavigableMap<MemorySegment, Entry<MemorySegment>> flushingStorage;

    private final Arena arena = Arena.ofShared();

    private final ReadWriteLock lock = new ReentrantReadWriteLock();

    private final AtomicLong inMemorySize = new AtomicLong();

    private final ExecutorService compactService = Executors.newSingleThreadExecutor();

    private final ExecutorService flushService = Executors.newSingleThreadExecutor();

    private final Path dir;

    private List<SSTable> ssTables;

    private final long flushThresholdBytes;

    public MemorySegmentDao(Config config) throws IOException {
        dir = config.basePath().resolve(Utils.DIR_NAME);
        flushThresholdBytes = config.flushThresholdBytes();

        Files.createDirectories(dir);
        endCompaction();

        try (Stream<Path> paths = Files.list(dir)) {
            ssTables = paths.map(path -> {
                        try {
                            return SSTable.fromPathAndArena(path, arena);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .sorted(Comparator.comparingInt(SSTable::number))
                    .collect(Collectors.toCollection(ArrayList::new));
        }
    }

    @Override
    public Iterator<Entry<MemorySegment>> get(MemorySegment from, MemorySegment to) {
        List<Iterator<Entry<MemorySegment>>> iterators = new ArrayList<>(ssTables.size() + 2);
        ssTables.forEach(ssTable -> iterators.add(new MemorySegmentIterator(from, to, ssTable.page())));
        if (flushingStorage != null) {
            iterators.add(Utils.getMapIterator(flushingStorage, from, to));
        }
        iterators.add(Utils.getMapIterator(inMemoryStorage, from, to));

        return new MergeIterator(iterators);
    }

    private Iterator<Entry<MemorySegment>> allOnDisk() {
        List<Iterator<Entry<MemorySegment>>> iterators = new ArrayList<>(ssTables.size());
        ssTables.forEach(ssTable -> iterators.add(new MemorySegmentIterator(null, null, ssTable.page())));

        return new MergeIterator(iterators);
    }

    @Override
    public Entry<MemorySegment> get(MemorySegment key) {
        return Utils.nextOrNull(get(key, null));
    }

    @Override
    public void upsert(Entry<MemorySegment> entry) {
        final long newByteSize;
        lock.readLock().lock();
        try {
            if (inMemorySize.get() > flushThresholdBytes && flushingStorage != null) {
                throw new IllegalStateException("Flushing is in progress");
            }
            Entry<MemorySegment> previousEntry = inMemoryStorage.put(entry.key(), entry);
            newByteSize = inMemorySize.addAndGet(Utils.getByteSize(entry) - Utils.getByteSize(previousEntry));
        } finally {
            lock.readLock().unlock();
        }

        if (newByteSize > flushThresholdBytes) {
            flush();
        }
    }


    @Override
    public void flush() {
        flushService.execute(() -> {
            int newNumber;
            lock.writeLock().lock();
            try {
                if (inMemoryStorage.isEmpty()) {
                    return;
                }
                flushingStorage = inMemoryStorage;
                inMemoryStorage = Utils.newConcurrentMap();
                inMemorySize.set(0);
                newNumber = ssTables.stream()
                        .mapToInt(SSTable::number)
                        .max()
                        .orElse(0) + 1;
            } finally {
                lock.writeLock().unlock();
            }

            Path newPath = Utils.getSSTablePath(dir, newNumber);
            try {
                Utils.saveOnDisk(newPath, flushingStorage.values().iterator());
            } catch (IOException e) {
                logErrorAndExit("Saving new file while flushing failed", e);
                return;
            }

            SSTable newSSTable;
            try {
                newSSTable = SSTable.fromPathAndArena(newPath, arena);
            } catch (IOException e) {
                logErrorAndExit("Opening new file after flushing failed", e);
                return;
            }

            lock.writeLock().lock();
            try {
                ssTables.add(newSSTable);
                flushingStorage = null;
            } finally {
                lock.writeLock().unlock();
            }
        });
    }

    @Override
    public void close() throws IOException {
        if (!arena.scope().isAlive()) {
            return;
        }

        flush();

        flushService.close();
        compactService.close();

        arena.close();
    }

    @Override
    public void compact() {
        compactService.execute(() -> {
            Set<SSTable> oldSSTables;
            lock.writeLock().lock();
            try {
                if (ssTables.size() < 2) {
                    return;
                }
                oldSSTables = new HashSet<>(ssTables);
            } finally {
                lock.writeLock().unlock();
            }

            Iterator<Entry<MemorySegment>> allOnDisk = allOnDisk();
            if (!allOnDisk.hasNext()) {
                rewriteAndRemoveOldTables(oldSSTables, null);
                return;
            }

            Path newPath = Utils.getSSTablePath(dir, 0);
            try {
                Utils.saveOnDisk(newPath, allOnDisk());
            } catch (IOException e) {
                logErrorAndExit("Saving new compaction file on disk failed", e);
                return;
            }

            SSTable newSSTable;
            try {
                newSSTable = SSTable.fromPathAndArena(newPath, arena);
            } catch (IOException e) {
                logErrorAndExit("Reading new file after compaction failed", e);
                return;
            }

            rewriteAndRemoveOldTables(oldSSTables, newSSTable);

            try {
                endCompaction();
            } catch (IOException e) {
                logErrorAndExit("Ending compaction failed", e);
                return;
            }

            SSTable movedSSTable = newSSTable.toMoved(dir);
            lock.writeLock().lock();
            try {
                ssTables.remove(newSSTable);
                ssTables.addFirst(movedSSTable);
            } finally {
                lock.writeLock().unlock();
            }
        });
    }

    private void endCompaction() throws IOException {
        Path oldPath = Utils.getSSTablePath(dir, 0);
        Path newPath = Utils.getSSTablePath(dir, 1);
        if (Files.exists(oldPath)) {
            Files.move(oldPath, newPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void logErrorAndExit(String message, Throwable e) {
        logger.log(Level.SEVERE, message, e);
        System.exit(-1);
    }

    private void rewriteAndRemoveOldTables(Set<SSTable> oldTables, SSTable newTable) {
        lock.writeLock().lock();
        try {
            List<SSTable> newSSTables = new ArrayList<>();
            if (newTable != null){
                newSSTables.add(newTable);
            }
            for (SSTable oldSSTable : ssTables) {
                if (!oldTables.contains(oldSSTable)) {
                    newSSTables.add(oldSSTable);
                }
            }
            ssTables = newSSTables;
        } finally {
            lock.writeLock().unlock();
        }

        for (SSTable oldSSTable : oldTables) {
            try {
                oldSSTable.delete();
            } catch (IOException e) {
                logErrorAndExit("Deleting old SSTables failed", e);
                return;
            }
        }
    }
}

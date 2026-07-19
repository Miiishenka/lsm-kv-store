package ru.vk.itmo.solution;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.SortedMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;

import ru.vk.itmo.Entry;

public class Utils {
    public static final Comparator<MemorySegment> MEMORY_SEGMENT_COMPARATOR = (a, b) -> {
        long mismatch = a.mismatch(b);
        if (mismatch == -1) {
            return 0;
        }

        if (mismatch == a.byteSize()) {
            return -1;
        }

        if (mismatch == b.byteSize()) {
            return 1;
        }

        byte b1 = a.getAtIndex(ValueLayout.JAVA_BYTE, mismatch);
        byte b2 = b.getAtIndex(ValueLayout.JAVA_BYTE, mismatch);

        return Byte.compare(b1, b2);
    };

    public static final Comparator<PeekIterator> PEEK_ITERATOR_COMPARATOR =
            Comparator.comparing(peekIterator -> peekIterator.peek().key(), MEMORY_SEGMENT_COMPARATOR);

    public static final Comparator<PeekIterator> PEEK_ITERATOR_ORDER_COMPARATOR =
            PEEK_ITERATOR_COMPARATOR.thenComparing(o -> -o.id);

    public static final String DIR_NAME = "ss-table";

    public static final String SS_TABLE_PREFIX = "ss-table";

    public static <T> T nextOrNull(Iterator<T> iterator) {
        return iterator.hasNext() ? iterator.next() : null;
    }

    private static <K, V> SortedMap<K, V> getSubMap(SortedMap<K, V> sortedMap, K from, K to) {
        if (from == null && to == null) {
            return sortedMap;
        }

        if (from == null) {
            return sortedMap.headMap(to);
        }

        if (to == null) {
            return sortedMap.tailMap(from);
        }

        return sortedMap.subMap(from, to);
    }

    public static void saveOnDisk(Path path, Iterator<Entry<MemorySegment>> iterator) throws IOException {
        List<Entry<MemorySegment>> entries = new ArrayList<>();
        while (iterator.hasNext()) {
            entries.add(iterator.next());
        }

        long dataSize = 0;
        long count = 0;
        for (Entry<MemorySegment> entry : entries) {
            dataSize += entry.key().byteSize();
            MemorySegment value = entry.value();
            if (value != null) {
                dataSize += value.byteSize();
            }
            count++;
        }
        long indexSize = count * 2 * Long.BYTES;

        try (
                FileChannel fileChannel = FileChannel.open(
                        path,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.READ,
                        StandardOpenOption.CREATE
                );
                Arena writeArena = Arena.ofConfined()
        ) {
            MemorySegment fileSegment = fileChannel.map(
                    FileChannel.MapMode.READ_WRITE,
                    0,
                    indexSize + dataSize,
                    writeArena
            );

            // index:
            // |key0_Start|value0_Start|key1_Start|value1_Start|key2_Start|value2_Start|...
            // key0_Start = data start = end of index
            long dataOffset = indexSize;
            int indexOffset = 0;
            for (Entry<MemorySegment> entry : entries) {
                fileSegment.set(ValueLayout.JAVA_LONG_UNALIGNED, indexOffset, dataOffset);
                dataOffset += entry.key().byteSize();
                indexOffset += Long.BYTES;

                MemorySegment value = entry.value();
                if (value == null) {
                    fileSegment.set(ValueLayout.JAVA_LONG_UNALIGNED, indexOffset, tombstone(dataOffset));
                } else {
                    fileSegment.set(ValueLayout.JAVA_LONG_UNALIGNED, indexOffset, dataOffset);
                    dataOffset += value.byteSize();
                }
                indexOffset += Long.BYTES;
            }

            // data:
            // |key0|value0|key1|value1|...
            dataOffset = indexSize;
            for (Entry<MemorySegment> entry : entries) {
                MemorySegment key = entry.key();
                MemorySegment.copy(key, 0, fileSegment, dataOffset, key.byteSize());
                dataOffset += key.byteSize();

                MemorySegment value = entry.value();
                if (value != null) {
                    MemorySegment.copy(value, 0, fileSegment, dataOffset, value.byteSize());
                    dataOffset += value.byteSize();
                }
            }
        }
    }

    public static MemorySegment slice(MemorySegment page, long start, long end) {
        return page.asSlice(start, end - start);
    }

    public static long indexOf(MemorySegment segment, MemorySegment key) {
        long recordsCount = recordsCount(segment);

        long left = 0;
        long right = recordsCount - 1;
        while (left <= right) {
            long mid = (left + right) >>> 1;

            long startOfKey = startOfKey(segment, mid);
            long endOfKey = endOfKey(segment, mid);
            long mismatch = MemorySegment.mismatch(segment, startOfKey, endOfKey, key, 0, key.byteSize());
            if (mismatch == -1) {
                return mid;
            }

            if (mismatch == key.byteSize()) {
                right = mid - 1;
                continue;
            }

            if (mismatch == endOfKey - startOfKey) {
                left = mid + 1;
                continue;
            }

            int b1 = Byte.toUnsignedInt(segment.get(ValueLayout.JAVA_BYTE, startOfKey + mismatch));
            int b2 = Byte.toUnsignedInt(key.get(ValueLayout.JAVA_BYTE, mismatch));
            if (b1 > b2) {
                right = mid - 1;
            } else {
                left = mid + 1;
            }
        }

        return tombstone(left);
    }

    public static long startOfKey(MemorySegment segment, long recordIndex) {
        return segment.get(ValueLayout.JAVA_LONG_UNALIGNED, recordIndex * 2 * Long.BYTES);
    }

    public static long endOfKey(MemorySegment segment, long recordIndex) {
        return normalizedStartOfValue(segment, recordIndex);
    }

    private static long normalizedStartOfValue(MemorySegment segment, long recordIndex) {
        return normalize(startOfValue(segment, recordIndex));
    }

    public static long startOfValue(MemorySegment segment, long recordIndex) {
        return segment.get(ValueLayout.JAVA_LONG_UNALIGNED, recordIndex * 2 * Long.BYTES + Long.BYTES);
    }

    public static long endOfValue(MemorySegment segment, long recordIndex, long recordsCount) {
        if (recordIndex < recordsCount - 1) {
            return startOfKey(segment, recordIndex + 1);
        }
        return segment.byteSize();
    }

    private static long tombstone(long offset) {
        return 1L << 63 | offset;
    }

    public static long normalize(long value) {
        return value & ~(1L << 63);
    }

    public static long recordsCount(MemorySegment segment) {
        long indexSize = indexSize(segment);
        return indexSize / Long.BYTES / 2;
    }

    public static long indexSize(MemorySegment segment) {
        return segment.get(ValueLayout.JAVA_LONG_UNALIGNED, 0);
    }

    public static long getByteSize(Entry<MemorySegment> entry) {
        if (entry == null) {
            return 0;
        }

        MemorySegment key = entry.key();
        MemorySegment value = entry.value();

        return key.byteSize() + (value != null ? value.byteSize() : 0);
    }

    public static ConcurrentNavigableMap<MemorySegment, Entry<MemorySegment>> newConcurrentMap() {
        return new ConcurrentSkipListMap<>(MEMORY_SEGMENT_COMPARATOR);
    }

    public static <K, V> Iterator<V> getMapIterator(SortedMap<K, V> sortedMap, K from, K to) {
        return getSubMap(sortedMap, from, to).values().iterator();
    }

    public static Path getSSTablePath(Path dir, int number) {
        return dir.resolve(SS_TABLE_PREFIX + number);
    }

    private Utils() {
    }
}

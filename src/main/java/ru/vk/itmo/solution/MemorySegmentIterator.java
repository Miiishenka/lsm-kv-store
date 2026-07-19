package ru.vk.itmo.solution;

import java.lang.foreign.MemorySegment;
import java.util.Iterator;
import java.util.NoSuchElementException;

import ru.vk.itmo.BaseEntry;
import ru.vk.itmo.Entry;

public class MemorySegmentIterator implements Iterator<Entry<MemorySegment>> {
    private long index;
    private final MemorySegment page;
    private final long recordIndexTo;
    private final long recordsCount;

    public MemorySegmentIterator(MemorySegment from, MemorySegment to, MemorySegment page) {
        this.page = page;
        index = from == null ? 0 : Utils.normalize(Utils.indexOf(page, from));
        recordIndexTo = to == null ? Utils.recordsCount(page) : Utils.normalize(Utils.indexOf(page, to));
        recordsCount = Utils.recordsCount(page);
    }

    @Override
    public boolean hasNext() {
        return index < recordIndexTo;
    }

    @Override
    public Entry<MemorySegment> next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        MemorySegment key = Utils.slice(page, Utils.startOfKey(page, index), Utils.endOfKey(page, index));
        long startOfValue = Utils.startOfValue(page, index);
        MemorySegment value = startOfValue < 0
                ? null
                : Utils.slice(page, startOfValue, Utils.endOfValue(page, index, recordsCount));
        index++;
        return new BaseEntry<>(key, value);
    }
}

package ru.vk.itmo.solution;

import java.lang.foreign.MemorySegment;
import java.util.Iterator;

import ru.vk.itmo.Entry;

public class PeekIterator implements Iterator<Entry<MemorySegment>> {
    public final int id;
    private final Iterator<Entry<MemorySegment>> iterator;
    private Entry<MemorySegment> peek;

    PeekIterator(int id, Iterator<Entry<MemorySegment>> iterator) {
        this.id = id;
        this.iterator = iterator;
        this.peek = nextOrNull();
    }

    @Override
    public boolean hasNext() {
        return peek != null;
    }

    @Override
    public Entry<MemorySegment> next() {
        Entry<MemorySegment> peek = this.peek;
        this.peek = nextOrNull();
        return peek;
    }

    public Entry<MemorySegment> peek() {
        return peek;
    }

    private Entry<MemorySegment> nextOrNull() {
        return Utils.nextOrNull(iterator);
    }
}
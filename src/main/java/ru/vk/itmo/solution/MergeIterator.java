package ru.vk.itmo.solution;

import java.lang.foreign.MemorySegment;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.PriorityQueue;
import java.util.Queue;

import ru.vk.itmo.Entry;

public class MergeIterator implements Iterator<Entry<MemorySegment>> {
    private final Queue<PeekIterator> queue = new PriorityQueue<>(Utils.PEEK_ITERATOR_ORDER_COMPARATOR);

    private PeekIterator currentPeekIterator;

    public MergeIterator(List<Iterator<Entry<MemorySegment>>> iterators) {
        for (int id = 0; id < iterators.size(); id++) {
            Iterator<Entry<MemorySegment>> iterator = iterators.get(id);
            if (iterator.hasNext()) {
                queue.add(new PeekIterator(id, iterator));
            }
        }
    }

    @Override
    public boolean hasNext() {
        return getNextPeekIterator() != null;
    }

    @Override
    public Entry<MemorySegment> next() {
        PeekIterator selectedIterator = getNextPeekIterator();
        if (selectedIterator == null) {
            throw new NoSuchElementException();
        }

        currentPeekIterator = null;
        return moveIterator(selectedIterator);
    }

    private PeekIterator getNextPeekIterator() {
        while (currentPeekIterator == null) {
            currentPeekIterator = queue.poll();
            if (currentPeekIterator == null) {
                return null;
            }

            while (!queue.isEmpty() && Utils.PEEK_ITERATOR_COMPARATOR.compare(currentPeekIterator, queue.element()) == 0) {
                moveIterator(queue.poll());
            }

            Entry<MemorySegment> peekEntry = currentPeekIterator.peek();
            if (peekEntry == null || peekEntry.value() == null) {
                moveIterator(currentPeekIterator);
                currentPeekIterator = null;
            }
        }

        return currentPeekIterator;
    }

    private Entry<MemorySegment> moveIterator(PeekIterator iterator) {
        Entry<MemorySegment> next = iterator.next();
        if (iterator.hasNext()) {
            queue.add(iterator);
        }
        return next;
    }
}

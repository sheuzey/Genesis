package com.heuzey.genesis.tape;

/** Things in order, added at the end and removed from the front, both without shifting the rest. */
final class Ring<T> {

    private Object[] slots = new Object[1024];
    private int head;
    private int size;

    int size() {
        return size;
    }

    /** 0 is the oldest. */
    @SuppressWarnings("unchecked")
    T get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(index);
        }
        return (T) slots[(head + index) & (slots.length - 1)];
    }

    void add(T added) {
        if (size == slots.length) {
            Object[] bigger = new Object[slots.length * 2];
            for (int i = 0; i < size; i++) {
                bigger[i] = get(i);
            }
            slots = bigger;
            head = 0;
        }
        slots[(head + size++) & (slots.length - 1)] = added;
    }

    T removeOldest() {
        T oldest = get(0);
        slots[head] = null;
        head = (head + 1) & (slots.length - 1);
        size--;
        return oldest;
    }

    void clear() {
        slots = new Object[1024];
        head = 0;
        size = 0;
    }
}

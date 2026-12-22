package com.heuzey.genesis.tape;

/** Rows in order, added at the end and removed from the front, both without shifting the rest. */
final class RowRing {

    private TapeRow[] slots = new TapeRow[1024];
    private int head;
    private int size;

    int size() {
        return size;
    }

    /** 0 is the oldest. */
    TapeRow get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(index);
        }
        return slots[(head + index) & (slots.length - 1)];
    }

    void add(TapeRow row) {
        if (size == slots.length) {
            TapeRow[] bigger = new TapeRow[slots.length * 2];
            for (int i = 0; i < size; i++) {
                bigger[i] = get(i);
            }
            slots = bigger;
            head = 0;
        }
        slots[(head + size++) & (slots.length - 1)] = row;
    }

    TapeRow removeOldest() {
        TapeRow row = get(0);
        slots[head] = null;
        head = (head + 1) & (slots.length - 1);
        size--;
        return row;
    }

    void clear() {
        slots = new TapeRow[1024];
        head = 0;
        size = 0;
    }
}

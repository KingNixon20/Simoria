package com.simoria.simulation

/**
 * Allocation-free open-addressed set for non-negative cell indices.
 * Water flow runs every tick, so avoiding boxed HashSet<Int> churn keeps
 * the simulation tick cheap and GC-quiet.
 */
internal class IntHashSet(initialCapacity: Int = 64) {

    private var keys: IntArray
    private var mask: Int
    private var count = 0
    private var used = 0

    val size: Int get() = count

    init {
        var cap = 8
        while (cap < initialCapacity) cap = cap shl 1
        keys = IntArray(cap)
        mask = cap - 1
    }

    fun clear() {
        java.util.Arrays.fill(keys, 0)
        count = 0
        used = 0
    }

    /** Keys are stored +1 so 0 marks an empty slot. -0? never negative input. */
    fun add(key: Int): Boolean {
        if (used * 3 >= keys.size * 2) {
            // Tombstones count toward `used`; compact into the smallest
            // power-of-two capacity that keeps the live load under 2/3.
            var cap = 16
            while (cap * 2 < count * 3) cap = cap shl 1
            rehash(cap)
        }
        val k = key + 1
        var i = mix(key) and mask
        while (true) {
            val cur = keys[i]
            if (cur == 0) {
                keys[i] = k
                count++
                used++
                return true
            }
            if (cur == k) return false
            i = (i + 1) and mask
        }
    }

    fun remove(key: Int): Boolean {
        val k = key + 1
        var i = mix(key) and mask
        while (true) {
            val cur = keys[i]
            if (cur == 0) return false
            if (cur == k) {
                keys[i] = -1
                count--
                return true
            }
            i = (i + 1) and mask
        }
    }

    fun contains(key: Int): Boolean {
        val k = key + 1
        var i = mix(key) and mask
        while (true) {
            val cur = keys[i]
            if (cur == 0) return false
            if (cur == k) return true
            i = (i + 1) and mask
        }
    }

    /** Writes all keys into [out] and returns the count written. */
    fun snapshotInto(out: IntArray): Int {
        if (count == 0) return 0
        var n = 0
        for (k in keys) {
            if (k > 0) {
                if (n >= out.size) break
                out[n++] = k - 1
            }
        }
        return n
    }

    private fun rehash(newCap: Int) {
        val old = keys
        keys = IntArray(newCap)
        mask = newCap - 1
        used = 0
        for (k in old) {
            if (k > 0) {
                var i = mix(k - 1) and mask
                while (keys[i] != 0) i = (i + 1) and mask
                keys[i] = k
                used++
            }
        }
    }

    private fun mix(key: Int): Int {
        var h = key * 0x9E3779B1.toInt()
        h = h xor (h ushr 15)
        return h
    }
}

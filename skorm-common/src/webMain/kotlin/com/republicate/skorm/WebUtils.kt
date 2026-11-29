package com.republicate.skorm

actual class BitSet actual constructor(size: Int) {

    private val bits = Array(size) { false }

    actual operator fun get(index: Int) = bits[index]

    actual fun set(index: Int, value: Boolean) {
        bits[index] = value
    }

    actual fun set(index: Int) {
        set(index, true)
    }

    actual fun clear(index: Int) {
        bits[index] = false
    }

    actual fun or(another: BitSet) {
        for (index in 0..bits.size - 1) {
            bits[index] =  bits[index] || another.bits[index]
        }
    }

    actual fun clear() {
        for (index in 0..bits.size - 1) {
            bits[index] = false
        }
    }

    actual fun nextSetBit(): Int {
        return nextSetBit(0)
    }

    actual fun nextSetBit(startIndex: Int): Int {
        for (index in startIndex .. bits.size - 1) {
            if (bits[index]) return index
        }
        return -1
    }
}

// a Kotlin object's get(String) has no name to look up here; a JS property is not one: a string has a length
actual fun Any.hasGenericGetter(): Boolean = false

actual fun Any.callGenericGetter(key: String): Any? = null

//actual open class SQLException actual constructor(message: String?, cause: Throwable?): Exception(message, cause) {
//    actual constructor(): this(null, null)
//    actual constructor(message: String?): this(message, null)
//    actual constructor(cause: Throwable?): this(null, cause)
//}

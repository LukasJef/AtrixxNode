package org.atrixx.node.install

/** Compares dotted versions numerically ("1.21.10" > "1.21.9"); non-numeric parts compare as text. */
object VersionComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val pa = a.split('.', '-', '+', '_')
        val pb = b.split('.', '-', '+', '_')
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrNull(i) ?: return -1
            val y = pb.getOrNull(i) ?: return 1
            val xi = x.toIntOrNull()
            val yi = y.toIntOrNull()
            val c = when {
                xi != null && yi != null -> xi.compareTo(yi)
                xi != null -> 1 // release number beats "pre"/"rc" text
                yi != null -> -1
                else -> x.compareTo(y)
            }
            if (c != 0) return c
        }
        return 0
    }
}

fun List<String>.sortedVersionsDesc() = sortedWith(VersionComparator.reversed())

/** True for plain release ids like "1.21.4" or "26.3" (no snapshots, pre-releases, rcs). */
fun isRelease(v: String) = Regex("""^\d+\.\d+(\.\d+)?$""").matches(v)

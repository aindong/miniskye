package dev.miniskye

import kotlin.math.abs

/** Where things float, in plain numbers so the tests run without a phone. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    fun grow(by: Int) = Box(left - by, top - by, right + by, bottom + by)
}

/** A throw decides the side. Without one the nearer edge wins. */
fun snapsRight(center: Float, speed: Float, width: Int, throwSpeed: Float) =
    if (abs(speed) > throwSpeed) speed > 0 else center > width / 2f

/** The top of something [size] tall, centered on [center] as far as [from] and [to] allow. */
fun fit(center: Int, size: Int, from: Int, to: Int) = (center - size / 2).coerceAtMost(to - size).coerceAtLeast(from)

/** The nearest new center for something [size] tall that leaves [y] free, or null if there is no room. */
fun stepAside(center: Int, size: Int, y: Int, gap: Int, from: Int, to: Int): Int? {
    val half = (size + 1) / 2
    return listOf(y - gap - half, y + gap + half)
        .filter { it - half >= from && it + half <= to }
        .minByOrNull { abs(it - center) }
}

/** Compares two pictures of the same [width], without looking inside the [holes]. */
fun sameOutside(holes: List<Box>, a: IntArray, b: IntArray, width: Int) =
    a.indices.all { i -> a[i] == b[i] || holes.any { it.contains(i % width, i / width) } }

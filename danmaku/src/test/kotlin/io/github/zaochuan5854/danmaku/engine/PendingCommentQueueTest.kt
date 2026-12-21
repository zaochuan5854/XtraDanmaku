package io.github.zaochuan5854.danmaku.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingCommentQueueTest {
    private class FakeClock(var nowNanos: Long = 0L) {
        fun now(): Long = nowNanos
    }

    @Test
    fun stopsWhenOverBudgetAndLeavesRestForNextCall() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<Int>(clock::now)
        for (item in 1..5) {
            queue.addLast(item, maxSize = 10) { error("unexpected drop") }
        }
        val uploaded = mutableListOf<Int>()
        val uploadCostNanos = 1_000_000L // 1 件 1ms
        val budgetNanos = 2_000_000L

        queue.drain(
            budgetNanos = budgetNanos,
            canUpload = { true },
            upload = { item ->
                uploaded += item
                clock.nowNanos += uploadCostNanos
            },
            onDrop = { error("unexpected drop") },
        )

        assertEquals(listOf(1, 2), uploaded)
        assertEquals(3, queue.size)

        queue.drain(
            budgetNanos = budgetNanos,
            canUpload = { true },
            upload = { item ->
                uploaded += item
                clock.nowNanos += uploadCostNanos
            },
            onDrop = { error("unexpected drop") },
        )
        assertEquals(listOf(1, 2, 3, 4), uploaded)
        assertEquals(1, queue.size)
    }

    @Test
    fun alwaysUploadsAtLeastOneEvenWhenBudgetIsAlreadyExceeded() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<Int>(clock::now)
        for (item in 1..3) {
            queue.addLast(item, maxSize = 10) { error("unexpected drop") }
        }
        val uploaded = mutableListOf<Int>()

        queue.drain(
            budgetNanos = 2_000_000L,
            canUpload = { true },
            upload = { item ->
                uploaded += item
                clock.nowNanos += 5_000_000L // 1 件で予算超過
            },
            onDrop = { error("unexpected drop") },
        )
        assertEquals(listOf(1), uploaded)
        assertEquals(2, queue.size)
    }

    @Test
    fun alwaysUploadsAtLeastOneWithZeroBudget() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<Int>(clock::now)
        queue.addLast(1, maxSize = 10) { error("unexpected drop") }
        queue.addLast(2, maxSize = 10) { error("unexpected drop") }
        val uploaded = mutableListOf<Int>()

        queue.drain(
            budgetNanos = 0L,
            canUpload = { true },
            upload = { item -> uploaded += item },
            onDrop = { error("unexpected drop") },
        )

        assertEquals(listOf(1), uploaded)
        assertEquals(1, queue.size)
    }

    @Test
    fun dropsOldestWhenQueueExceedsCap() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<Int>(clock::now)
        val dropped = mutableListOf<Int>()
        for (item in 1..4) {
            queue.addLast(item, maxSize = 3) { dropped += it }
        }

        assertEquals(listOf(1), dropped)
        assertEquals(3, queue.size)

        val remaining = mutableListOf<Int>()
        queue.drain(
            budgetNanos = 10_000_000L,
            canUpload = { true },
            upload = { item -> remaining += item },
            onDrop = { error("unexpected drop") },
        )
        assertEquals(listOf(2, 3, 4), remaining)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun dropsPendingWhenActiveCountReachedMaxComments() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<String>(clock::now)
        for (item in listOf("a", "b", "c")) {
            queue.addLast(item, maxSize = 10) { error("unexpected drop") }
        }
        var activeCount = 1
        val maxComments = 2
        val uploaded = mutableListOf<String>()
        val dropped = mutableListOf<String>()

        queue.drain(
            budgetNanos = 10_000_000L,
            canUpload = { activeCount < maxComments },
            upload = { item ->
                uploaded += item
                activeCount++
            },
            onDrop = { item -> dropped += item },
        )

        assertEquals(listOf("a"), uploaded)
        assertEquals(listOf("b", "c"), dropped)
        assertEquals(2, activeCount)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun dropsInvalidItemsWithoutConsumingBudget() {
        val clock = FakeClock()
        val queue = PendingCommentQueue<String>(clock::now)
        for (item in listOf("stale", "valid")) {
            queue.addLast(item, maxSize = 10) { error("unexpected drop") }
        }
        val uploaded = mutableListOf<String>()
        val dropped = mutableListOf<String>()

        queue.drain(
            budgetNanos = 1L,
            canUpload = { it != "stale" },
            upload = { item ->
                uploaded += item
                clock.nowNanos += 10L
            },
            onDrop = { item -> dropped += item },
        )

        assertEquals(listOf("stale"), dropped)
        assertEquals(listOf("valid"), uploaded)
        assertTrue(queue.isEmpty)
    }
}

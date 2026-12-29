package com.mg4.control.cloudsync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CloudSyncQueueTest {

    @Test
    fun fifoEnqueuePeekDeleteAndTrimWork() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val queue = CloudSyncQueue(ctx, dbName = "test_cloud_queue.db")
        try {
            queue.clear()
            assertEquals(0, queue.count())

            val id1 = queue.enqueue(1000L, """{"ts":1000,"soc":50}""")
            val id2 = queue.enqueue(2000L, """{"ts":2000,"soc":51}""")
            val id3 = queue.enqueue(3000L, """{"ts":3000,"soc":52}""")
            assertEquals(3, queue.count())

            val batch = queue.peekBatch(limit = 2)
            assertEquals(2, batch.size)
            assertEquals(id1, batch[0].id)
            assertEquals(id2, batch[1].id)

            val deleted = queue.deleteUpTo(id2)
            assertEquals(2, deleted)
            assertEquals(1, queue.count())
            assertEquals(id3, queue.peekBatch(10)[0].id)

            // Verify oldest rows are evicted when trimming to capacity.
            queue.enqueue(4000L, """{"ts":4000,"soc":53}""")
            queue.enqueue(5000L, """{"ts":5000,"soc":54}""")
            queue.trimTo(2)
            val remaining = queue.peekBatch(10)
            assertEquals(2, remaining.size)
            assertEquals(4000L, remaining[0].tsMs)
            assertEquals(5000L, remaining[1].tsMs)

            queue.clear()
            assertEquals(0, queue.count())
        } finally {
            queue.close()
        }
    }
}

package com.tyranor.next.ui.game

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualCoverBindsTest {
    @Test fun cancelledScreenKeepsTheGameBusyUntilItsBlockingWriteReturns() = runBlocking {
        val binds = ManualCoverBinds()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val job = launch {
            binds.run("first", 1L) {
                started.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
                null
            }
        }
        try {
            withTimeout(5_000) { started.await() }
            job.cancel()
            assertTrue(binds.isBinding("first"))
            assertFalse(binds.isBinding("second"))
            binds.run("first", 2L) { error("overlapping write after recreation") }
        } finally {
            release.countDown()
            job.join()
        }
        assertFalse(binds.isBinding("first"))
        assertEquals(1L, binds.failedSession)
    }
}

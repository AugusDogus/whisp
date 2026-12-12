package whisp.chat.feature.send

import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class SendSchedulerTest {
    private fun work(state: WorkInfo.State, runAttempts: Int) =
        WorkInfo(UUID.randomUUID(), state, emptySet(), Data.EMPTY, Data.EMPTY, runAttempts)

    @Test
    fun `resuming replaces a worker that is backing off after a failed run`() {
        assertEquals(
            ExistingWorkPolicy.REPLACE,
            SendScheduler.resumePolicy(listOf(work(WorkInfo.State.ENQUEUED, runAttempts = 2))),
        )
    }

    @Test
    fun `resuming keeps a running worker`() {
        assertEquals(
            ExistingWorkPolicy.KEEP,
            SendScheduler.resumePolicy(listOf(work(WorkInfo.State.RUNNING, runAttempts = 1))),
        )
    }

    @Test
    fun `resuming keeps a worker still waiting for its first run`() {
        assertEquals(
            ExistingWorkPolicy.KEEP,
            SendScheduler.resumePolicy(listOf(work(WorkInfo.State.ENQUEUED, runAttempts = 0))),
        )
    }

    @Test
    fun `resuming schedules a job whose work finished or was lost`() {
        assertEquals(ExistingWorkPolicy.REPLACE, SendScheduler.resumePolicy(emptyList()))
        assertEquals(
            ExistingWorkPolicy.REPLACE,
            SendScheduler.resumePolicy(listOf(work(WorkInfo.State.SUCCEEDED, runAttempts = 1))),
        )
    }
}

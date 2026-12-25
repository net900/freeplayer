package cn.freeplayer.mini.feature.settings

import cn.freeplayer.mini.core.net.FeedbackResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FeedbackViewModelTest {
    @Test fun failureDoesNotClearTheDraftOrRetryUntilExplicitlySentAgain() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val firstReply = CompletableDeferred<FeedbackResult>()
            val submissions = mutableListOf<String>()
            val model = FeedbackViewModel { message, _, _ ->
                submissions += message
                if (submissions.size == 1) firstReply.await() else FeedbackResult.SENT
            }
            model.edit(" ")
            model.send("mock", "1")
            model.edit("问题描述")
            advanceUntilIdle()
            assertTrue(submissions.isEmpty())
            model.send("mock", "1")
            model.send("mock", "1")
            advanceUntilIdle()
            assertEquals(FeedbackStatus.SENDING, model.state.value.status)
            assertFalse(model.state.value.canSend)
            assertEquals(listOf("问题描述"), submissions)

            firstReply.complete(FeedbackResult.NOT_CONFIRMED)
            advanceUntilIdle()
            assertEquals(FeedbackState("问题描述", FeedbackStatus.ERROR), model.state.value)
            assertTrue(model.state.value.canSend)
            assertEquals(1, submissions.size)

            model.send("mock", "1")
            advanceUntilIdle()
            assertEquals(listOf("问题描述", "问题描述"), submissions)
            assertEquals(FeedbackState("", FeedbackStatus.SENT), model.state.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun completingASendDoesNotDiscardNewText() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val reply = CompletableDeferred<FeedbackResult>()
            val model = FeedbackViewModel { _, _, _ -> reply.await() }
            model.edit("first")
            model.send("mock", "1")
            model.edit("unsubmitted edit")
            reply.complete(FeedbackResult.SENT)
            advanceUntilIdle()
            assertEquals(FeedbackState("unsubmitted edit", FeedbackStatus.SENT), model.state.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}

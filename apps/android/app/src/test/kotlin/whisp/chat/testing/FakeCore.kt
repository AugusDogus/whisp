package whisp.chat.testing

import whisp.chat.core.Account
import whisp.chat.core.AuthProvider
import whisp.chat.core.CoreException
import whisp.chat.core.DeviceInfo
import whisp.chat.core.Friend
import whisp.chat.core.InboxItem
import whisp.chat.core.InboxListener
import whisp.chat.core.NoHandle
import whisp.chat.core.OpenedWhisp
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxListener
import whisp.chat.core.SendInterruption
import whisp.chat.core.SendRequest
import whisp.chat.core.SendStep
import whisp.chat.core.SessionListener
import whisp.chat.core.SessionState
import whisp.chat.core.SignInRequest
import whisp.chat.core.Subscription
import whisp.chat.core.TransferOutcome
import whisp.chat.core.WhispCoreInterface

/**
 * In-memory [WhispCoreInterface]. Every call fails with `NotImplemented` (like the
 * contract stubs) unless a test overrides the matching handler. Never loads the
 * native library: [Subscription] uses UniFFI's `NoHandle` fake constructor.
 */
open class FakeCore : WhispCoreInterface {
    var session: SessionState = SessionState.SignedOut
    val calls = mutableListOf<String>()

    var onBeginSignIn: suspend (AuthProvider) -> SignInRequest = { notImplemented("begin_sign_in") }
    var onCompleteSignIn: suspend (String) -> Account = { notImplemented("complete_sign_in") }
    var onFriends: suspend () -> List<Friend> = { notImplemented("friends") }
    var onEnqueueSend: suspend (SendRequest) -> String = { notImplemented("enqueue_send") }
    var steps: ArrayDeque<() -> SendStep> = ArrayDeque()
    var onReportInterruption: suspend (String, SendInterruption) -> SendStep = { _, _ ->
        SendStep.Blocked("paused")
    }
    val transferResults = mutableListOf<Pair<String, TransferOutcome>>()
    var onPurgePlaintext: () -> Unit = {}

    private fun notImplemented(operation: String): Nothing = throw CoreException.NotImplemented(operation)

    override suspend fun acknowledgeViewed(deliveryId: String) = notImplemented("acknowledge_viewed")

    override suspend fun advanceSend(jobId: String): SendStep {
        calls += "advanceSend"
        val next = steps.removeFirstOrNull() ?: error("advanceSend called more often than scripted")
        return next()
    }

    override suspend fun beginSignIn(provider: AuthProvider): SignInRequest = onBeginSignIn(provider)

    override suspend fun completeSignIn(callbackUrl: String): Account {
        calls += "completeSignIn:$callbackUrl"
        return onCompleteSignIn(callbackUrl)
    }

    override suspend fun currentAccount(): Account = notImplemented("current_account")

    override suspend fun dismissSend(jobId: String) = notImplemented("dismiss_send")

    override suspend fun enqueueSend(request: SendRequest): String = onEnqueueSend(request)

    override suspend fun friends(): List<Friend> = onFriends()

    override suspend fun openWhisp(deliveryId: String): OpenedWhisp = notImplemented("open_whisp")

    override suspend fun outbox(): List<OutboxItem> = notImplemented("outbox")

    override suspend fun prepareDevice(): DeviceInfo = notImplemented("prepare_device")

    override fun purgePlaintext() {
        calls += "purgePlaintext"
        onPurgePlaintext()
    }

    override fun recordTransferResult(transferTag: String, outcome: TransferOutcome) {
        transferResults += transferTag to outcome
    }

    override suspend fun refreshInbox(): List<InboxItem> = notImplemented("refresh_inbox")

    override suspend fun releaseWhisp(deliveryId: String) = notImplemented("release_whisp")

    override suspend fun reportSendInterruption(jobId: String, reason: SendInterruption): SendStep {
        calls += "reportSendInterruption:$reason"
        return onReportInterruption(jobId, reason)
    }

    override suspend fun restoreSession(): SessionState {
        calls += "restoreSession"
        return session
    }

    override suspend fun retrySend(jobId: String) = notImplemented("retry_send")

    override fun sessionState(): SessionState = session

    override suspend fun signOut() {
        session = SessionState.SignedOut
    }

    override fun subscribeInbox(listener: InboxListener): Subscription = Subscription(NoHandle)

    override fun subscribeOutbox(listener: OutboxListener): Subscription = Subscription(NoHandle)

    override fun subscribeSession(listener: SessionListener): Subscription {
        listener.onSessionChanged(session)
        return Subscription(NoHandle)
    }
}

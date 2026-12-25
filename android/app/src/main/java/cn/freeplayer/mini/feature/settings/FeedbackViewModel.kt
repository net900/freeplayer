package cn.freeplayer.mini.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.freeplayer.mini.core.net.FeedbackResult
import cn.freeplayer.mini.core.net.FeedbackService
import cn.freeplayer.mini.core.net.MAX_FEEDBACK_CHARS
import cn.freeplayer.mini.core.net.feedbackCharCount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class FeedbackStatus { EDITING, SENDING, SENT, ERROR }

internal data class FeedbackState(
    val draft: String = "",
    val status: FeedbackStatus = FeedbackStatus.EDITING,
) {
    val canSend: Boolean get() = status != FeedbackStatus.SENDING && draft.isNotBlank()
}

/** Drafts and in-flight sends survive recreation, but are never saved to disk. */
internal class FeedbackViewModel(
    private val submit: suspend (String, String, String) -> FeedbackResult = FeedbackService()::send,
) : ViewModel() {
    private val mutableState = MutableStateFlow(FeedbackState())
    val state = mutableState.asStateFlow()

    fun edit(draft: String) {
        val current = state.value
        if (current.draft == draft || feedbackCharCount(draft) > MAX_FEEDBACK_CHARS) return
        val status = if (current.status == FeedbackStatus.SENDING) current.status else FeedbackStatus.EDITING
        mutableState.value = FeedbackState(draft, status)
    }

    fun send(device: String, version: String) {
        val pending = state.value
        if (!pending.canSend) return
        mutableState.value = pending.copy(status = FeedbackStatus.SENDING)
        viewModelScope.launch {
            val sent = submit(pending.draft, device, version) == FeedbackResult.SENT
            val current = state.value
            // Retain text typed after tapping send, even if the earlier submission succeeded.
            val draft = if (sent && current.draft == pending.draft) "" else current.draft
            mutableState.value = FeedbackState(draft, if (sent) FeedbackStatus.SENT else FeedbackStatus.ERROR)
        }
    }
}

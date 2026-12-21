package io.github.iverlein.kodama.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Each account's link state, for the screen and the status notification. */
object Bridge {
    data class Status(val state: LinkState, val detail: String?)

    private val _status = MutableStateFlow<Map<String, Status>>(emptyMap())
    val status: StateFlow<Map<String, Status>> = _status

    fun set(accountId: String, state: LinkState, detail: String?) =
        _status.update { it + (accountId to Status(state, detail)) }

    fun drop(accountId: String) = _status.update { it - accountId }
}

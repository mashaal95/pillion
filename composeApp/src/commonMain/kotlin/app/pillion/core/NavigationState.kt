package app.pillion.core

import kotlinx.coroutines.flow.MutableStateFlow

object NavigationState {
    val active = MutableStateFlow(false)
    val turnText = MutableStateFlow("")
    val eta = MutableStateFlow("")
    val distance = MutableStateFlow("")
    val turnIcon = MutableStateFlow<Byte>(0)
}


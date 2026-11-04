package it.maicol07.mmail.core

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

abstract class StateViewModel<S>(initialState: S) : ViewModel() {
    private val mutableState = MutableStateFlow(initialState)
    val uiState: StateFlow<S> = mutableState.asStateFlow()
    protected val state: S get() = mutableState.value
    protected fun update(reducer: S.() -> S) = mutableState.update { it.reducer() }
}

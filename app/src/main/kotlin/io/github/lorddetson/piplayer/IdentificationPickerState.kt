package io.github.lorddetson.piplayer

/** Tracks a picker request while Android returns from DocumentsUI or recreates its host activity. */
internal enum class IdentificationPickerState {
    IDLE, PENDING, IN_FLIGHT, REOPEN_AFTER_RESULT;

    fun requested(): IdentificationPickerState = when (this) {
        IDLE, PENDING -> PENDING
        IN_FLIGHT, REOPEN_AFTER_RESULT -> REOPEN_AFTER_RESULT
    }

    fun opened(): IdentificationPickerState {
        check(this == PENDING)
        return IN_FLIGHT
    }

    fun completed(selected: Boolean): IdentificationPickerState =
        if (this == REOPEN_AFTER_RESULT && !selected) PENDING else IDLE

    companion object {
        fun restore(saved: String?): IdentificationPickerState = entries.firstOrNull { it.name == saved } ?: IDLE
    }
}

package dev.brocode.terminal.ui

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.brocode.terminal.TerminalHub

internal fun createTerminalViewClient(
    context: Context,
    view: TerminalView,
    getSuggestionsEnabled: () -> Boolean,
    getScalePx: () -> Int,
    setScalePx: (Int) -> Unit,
): TerminalViewClient {
    return object : TerminalViewClient {
        override fun onScale(scale: Float): Float {
            if (scale < 0.9f || scale > 1.1f) {
                val delta = if (scale > 1f) 2 else -2
                setScalePx(getScalePx() + delta)
                return 1.0f
            }
            return scale
        }

        override fun onSingleTapUp(e: MotionEvent?) {
            if (e != null) {
                val emu = view.mEmulator
                if (emu != null) {
                    val colAndRow = try {
                        view.getColumnAndRow(e, true)
                    } catch (_: Exception) {
                        null
                    }
                    if (colAndRow != null && colAndRow.size >= 2) {
                        val resolvedUrl = TerminalHub.resolveUrlAtTap(emu, colAndRow[0], colAndRow[1])
                        if (!resolvedUrl.isNullOrBlank()) {
                            try {
                                TerminalHub.openUrlInBrowser(context, resolvedUrl)
                                return
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
            view.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }

        override fun shouldBackButtonBeMappedToEscape(): Boolean = false

        override fun shouldEnforceCharBasedInput(): Boolean = !getSuggestionsEnabled()

        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

        override fun isTerminalViewSelected(): Boolean = !getSuggestionsEnabled()

        override fun copyModeChanged(copyMode: Boolean) {}

        override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
            if (keyCode == KeyEvent.KEYCODE_ENTER && e?.action == KeyEvent.ACTION_DOWN && session != null) {
                if (!session.isRunning) {
                    TerminalHub.createNewTab()
                    return true
                }
            }
            return false
        }

        override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false

        override fun onLongPress(event: MotionEvent?): Boolean {
            if (event != null) {
                view.startTextSelectionMode(event)
                return true
            }
            return false
        }

        override fun readControlKey(): Boolean = TerminalHub.consumeCtrl()

        override fun readAltKey(): Boolean = TerminalHub.consumeAlt()

        override fun readShiftKey(): Boolean = false

        override fun readFnKey(): Boolean = false

        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
            return false
        }

        override fun onEmulatorSet() {
            view.setTerminalCursorBlinkerRate(500)
            view.setTerminalCursorBlinkerState(true, true)
            view.currentSession?.let { TerminalHub.onSessionEmulatorReady(it) }
        }

        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }
}

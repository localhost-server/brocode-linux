package dev.brocode.terminal

import dev.brocode.terminal.ui.functionKeySequence
import org.junit.Assert.assertEquals
import org.junit.Test

class FunctionKeySequenceTest {
    @Test
    fun standardXterm256ColorFunctionKeysF1ToF10() {
        assertEquals("\u001bOP", functionKeySequence(1))
        assertEquals("\u001bOQ", functionKeySequence(2))
        assertEquals("\u001bOR", functionKeySequence(3))
        assertEquals("\u001bOS", functionKeySequence(4))
        assertEquals("\u001b[15~", functionKeySequence(5))
        assertEquals("\u001b[17~", functionKeySequence(6))
        assertEquals("\u001b[18~", functionKeySequence(7))
        assertEquals("\u001b[19~", functionKeySequence(8))
        assertEquals("\u001b[20~", functionKeySequence(9))
        assertEquals("\u001b[21~", functionKeySequence(10))
    }

    @Test
    fun modifiedFunctionKeysWithCtrlAndAlt() {
        assertEquals("\u001b[1;3P", functionKeySequence(1, alt = true))
        assertEquals("\u001b[1;5S", functionKeySequence(4, ctrl = true))
        assertEquals("\u001b[17;5~", functionKeySequence(6, ctrl = true))
        assertEquals("\u001b[17;3~", functionKeySequence(6, alt = true))
        assertEquals("\u001b[21;7~", functionKeySequence(10, ctrl = true, alt = true))
    }
}

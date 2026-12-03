package com.termux.terminal

object PtyBridge {
    fun createPtyProcess(
        cmd: String,
        cwd: String,
        args: Array<String>,
        env: Array<String>,
        pidOut: IntArray,
        rows: Int,
        cols: Int,
    ): Int {
        return JNI.createSubprocess(cmd, cwd, args, env, pidOut, rows, cols)
    }

    fun resizePty(fd: Int, rows: Int, cols: Int) {
        JNI.setPtyWindowSize(fd, rows, cols)
    }

    fun waitForPid(pid: Int): Int {
        return JNI.waitFor(pid)
    }

    fun closeFd(fd: Int) {
        JNI.close(fd)
    }
}

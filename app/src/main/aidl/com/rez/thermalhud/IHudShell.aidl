package com.rez.thermalhud;

interface IHudShell {
    /** Shizuku reserved destroy transaction. */
    void destroy() = 16777114;
    /** Legacy (1.0.0) sampler; 1.0.1 samples in the app process via execT. Returns "". */
    String sample() = 1;
    /** Run a command in the auxiliary shell (8 s timeout), returns stdout+stderr. */
    String exec(String cmd) = 2;
    int uid() = 3;
    /**
     * Run a command in the sampling shell with a timeout. On failure (timeout, shell died) the
     * result starts with "\u0001ERR <reason>\n" followed by any partial output.
     */
    String execT(String cmd, long timeoutMs) = 4;
    /** Same as execT but in the auxiliary shell (thermal unlock, diagnostics). */
    String execAux(String cmd, long timeoutMs) = 5;
}

package com.rez.thermalhud;

interface IHudShell {
    /** Shizuku reserved destroy transaction. */
    void destroy() = 16777114;
    /** One sample: "cpu=<c>;fps=<f|-1>;fpsSrc=<method>;layer=<name>;pkg=<pkg>;zone=<zone>". */
    String sample() = 1;
    /** Run a shell command (as the shell uid) in the persistent shell, returns stdout+stderr. */
    String exec(String cmd) = 2;
    int uid() = 3;
}

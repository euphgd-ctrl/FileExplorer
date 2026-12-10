package com.explorer.fileexplorer.core.storage;

interface IShizukuShellService {
    /** Runs [command] with `sh -c`; returns "<exitCode>\n<output>". The shell is killed after [timeoutMillis]. */
    String execute(String command, long timeoutMillis);
}

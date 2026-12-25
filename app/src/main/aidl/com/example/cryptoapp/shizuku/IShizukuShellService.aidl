package com.example.cryptoapp.shizuku;

/** Execute commands as shell/root within the Shizuku UserService process. */
interface IShizukuShellService {
    String[] execute(String command, int timeoutSeconds) = 1;
    void destroy() = 16777114;
}

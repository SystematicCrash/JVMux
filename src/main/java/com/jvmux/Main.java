package com.jvmux;

import com.jvmux.observability.JvmuxEventListener;

/**
 * CLI entry point that bootstraps the JVMux proxy application.
 */
public class Main {

    /**
     * Launches JVMux using an optional config path from the first CLI argument.
     */
    public static void main(String[] args) throws Exception {
        String configPath = (args != null && args.length > 0) ? args[0] : null;
        try {
            Application.bootstrap(configPath);
        } catch (Exception e) {
            JvmuxEventListener.logStartupFailure(e);
            throw e;
        }
    }
}

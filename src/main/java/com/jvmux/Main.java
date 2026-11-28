package com.jvmux;

import com.jvmux.observability.JvmuxTelemetry;

public class Main {

    public static void main(String[] args) throws Exception {
        String configPath = (args != null && args.length > 0) ? args[0] : null;
        try {
            Application.bootstrap(configPath);
        } catch (Exception e) {
            JvmuxTelemetry.logStartupFailure(e);
            throw e;
        }
    }
}

package com.jvmux;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class Main {

    private static final Logger log = LogManager.getLogger(Main.class);

    public static void main(String[] args) throws Exception {
        String configPath = (args != null && args.length > 0) ? args[0] : null;
        try {
            Application.bootstrap(configPath);
        } catch (Exception e) {
            log.fatal("JVMux failed to start cleanly", e);
            throw e;
        }
    }
}

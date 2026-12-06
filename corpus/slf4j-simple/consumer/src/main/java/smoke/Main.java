package smoke;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Main {
    public static void main(String[] args) {
        System.setProperty("org.slf4j.simpleLogger.logFile", "System.out");
        // The binding is found through META-INF/services in the package's src/main/resources.
        Logger log = LoggerFactory.getLogger("smoke");
        log.info("bound to {}", LoggerFactory.getILoggerFactory().getClass().getName());
    }
}

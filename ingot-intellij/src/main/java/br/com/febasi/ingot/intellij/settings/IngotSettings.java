package br.com.febasi.ingot.intellij.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;

/**
 * Application settings: which {@code ingot} to run and how long a command may take. Nothing
 * secret is stored; git credentials stay with git.
 */
@Service(Service.Level.APP)
@State(name = "IngotSettings", storages = @Storage("ingot.xml"))
public final class IngotSettings implements PersistentStateComponent<IngotSettings.Values> {
    public static final int DEFAULT_TIMEOUT_SECONDS = 120;

    /** The stored values; public fields, as the XML serializer reads them. */
    public static final class Values {
        /** Absolute path of the executable; empty to search {@code PATH} and the install locations. */
        public String executable = "";
        /** Upper bound of one command, after which the process is destroyed. */
        public int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
    }

    private Values values = new Values();

    public static IngotSettings getInstance() {
        return ApplicationManager.getApplication().getService(IngotSettings.class);
    }

    @Override
    public Values getState() {
        return values;
    }

    @Override
    public void loadState(Values state) {
        values = state;
    }

    public String executable() {
        return values.executable == null ? "" : values.executable;
    }

    public void setExecutable(String path) {
        values.executable = path == null ? "" : path.trim();
    }

    public int timeoutSeconds() {
        return values.timeoutSeconds > 0 ? values.timeoutSeconds : DEFAULT_TIMEOUT_SECONDS;
    }

    public void setTimeoutSeconds(int seconds) {
        values.timeoutSeconds = seconds;
    }
}

package org.openpnp.telemetry;

import java.io.File;
import java.time.Instant;
import java.util.function.Supplier;

import org.openpnp.gui.MainFrame;
import org.openpnp.model.AbstractModelObject;
import org.openpnp.model.Job;
import org.openpnp.scripting.Scripting;
import org.openpnp.spi.Machine;
import org.openpnp.telemetry.api.ApiServer;
import org.openpnp.telemetry.api.MachineSnapshot;
import org.pmw.tinylog.Logger;
import org.simpleframework.xml.Attribute;
import org.simpleframework.xml.Root;

/**
 * The machine's telemetry settings, and the running parts they switch on: a log of events on
 * disk, and a read-only HTTP API on the loopback address. Both are off unless enabled, and with
 * both off nothing is listening to the machine at all.
 */
@Root
public class TelemetryService extends AbstractModelObject {
    public static final int DEFAULT_API_PORT = 8765;
    public static final String LOG_DIRECTORY = "telemetry";

    @Attribute(required = false)
    private boolean logEnabled = false;

    @Attribute(required = false)
    private boolean apiEnabled = false;

    @Attribute(required = false)
    private int apiPort = DEFAULT_API_PORT;

    private Machine machine;
    private Scripting scripting;
    private File configurationDirectory;
    private Supplier<Job> jobSupplier = TelemetryService::getJobOnScreen;
    private Supplier<String> jobStateSupplier = TelemetryService::getJobStateOnScreen;

    private TelemetryBus bus;
    private ScriptingEventTap scriptingTap;
    private MachineEventTap machineTap;
    private TelemetryBus.Subscription logSubscription;
    private TelemetryBus.Subscription statsSubscription;
    private TelemetryFileLog fileLog;
    private ApiServer apiServer;

    public boolean isLogEnabled() {
        return logEnabled;
    }

    public void setLogEnabled(boolean logEnabled) {
        boolean oldValue = this.logEnabled;
        this.logEnabled = logEnabled;
        firePropertyChange("logEnabled", oldValue, logEnabled);
    }

    public boolean isApiEnabled() {
        return apiEnabled;
    }

    public void setApiEnabled(boolean apiEnabled) {
        boolean oldValue = this.apiEnabled;
        this.apiEnabled = apiEnabled;
        firePropertyChange("apiEnabled", oldValue, apiEnabled);
    }

    public int getApiPort() {
        return apiPort;
    }

    public void setApiPort(int apiPort) {
        if (apiPort < 1 || apiPort > 65535) {
            throw new IllegalArgumentException("The API port must be between 1 and 65535.");
        }
        int oldValue = this.apiPort;
        this.apiPort = apiPort;
        firePropertyChange("apiPort", oldValue, apiPort);
    }

    /** Where the job and its state are read from; the job tab on screen unless set otherwise. */
    public void setJobSuppliers(Supplier<Job> jobSupplier, Supplier<String> jobStateSupplier) {
        this.jobSupplier = jobSupplier;
        this.jobStateSupplier = jobStateSupplier;
    }

    public synchronized boolean isRunning() {
        return bus != null;
    }

    public synchronized TelemetryBus getBus() {
        return bus;
    }

    public synchronized File getLogFile() {
        return fileLog == null ? null : fileLog.getFile();
    }

    /** @return the port the API is listening on, or -1 when it is not running. */
    public synchronized int getListeningPort() {
        return apiServer == null ? -1 : apiServer.getPort();
    }

    /**
     * Start whatever the settings enable, for the given machine. Does nothing when both the log
     * and the API are disabled. If any part fails to start, everything is stopped again.
     */
    public synchronized void start(Machine machine, Scripting scripting, File configurationDirectory)
            throws Exception {
        stop();
        this.machine = machine;
        this.scripting = scripting;
        this.configurationDirectory = configurationDirectory;
        if (!logEnabled && !apiEnabled) {
            return;
        }
        try {
            bus = new TelemetryBus();
            if (logEnabled) {
                fileLog = new TelemetryFileLog(new File(configurationDirectory, LOG_DIRECTORY), Instant.now());
                logSubscription = bus.subscribe(fileLog);
                Logger.info("Telemetry is being logged to {}", fileLog.getFile());
            }
            if (apiEnabled) {
                SessionStats stats = new SessionStats();
                statsSubscription = bus.subscribe(stats);
                apiServer = new ApiServer(apiPort, bus,
                        new MachineSnapshot(machine, bus, jobSupplier, jobStateSupplier, stats));
                Logger.info("Telemetry API is listening on http://localhost:{}{}, with a status page at http://localhost:{}/",
                        apiServer.getPort(), ApiServer.PREFIX, apiServer.getPort());
            }
            scriptingTap = new ScriptingEventTap(bus);
            scripting.addEventListener(scriptingTap);
            machineTap = new MachineEventTap(bus);
            machine.addListener(machineTap);
            if (machine.getPnpJobProcessor() != null) {
                machine.getPnpJobProcessor().addTextStatusListener(machineTap);
            }
        }
        catch (Exception e) {
            stop();
            throw e;
        }
    }

    /** Stop and start again with the present settings, for the machine it was last started for. */
    public synchronized void restart() throws Exception {
        if (machine == null) {
            return;
        }
        start(machine, scripting, configurationDirectory);
    }

    public synchronized void stop() {
        if (scriptingTap != null) {
            scripting.removeEventListener(scriptingTap);
            scriptingTap = null;
        }
        if (machineTap != null) {
            machine.removeListener(machineTap);
            if (machine.getPnpJobProcessor() != null) {
                machine.getPnpJobProcessor().removeTextStatusListener(machineTap);
            }
            machineTap = null;
        }
        if (apiServer != null) {
            apiServer.close();
            apiServer = null;
        }
        if (bus != null) {
            // Closing the bus delivers what is still queued, so the log is closed after it.
            bus.close();
            bus = null;
        }
        if (logSubscription != null) {
            logSubscription.close();
            logSubscription = null;
        }
        if (statsSubscription != null) {
            statsSubscription.close();
            statsSubscription = null;
        }
        if (fileLog != null) {
            fileLog.close();
            fileLog = null;
        }
    }

    private static Job getJobOnScreen() {
        MainFrame mainFrame = MainFrame.get();
        return mainFrame == null || mainFrame.getJobTab() == null ? null : mainFrame.getJobTab().getJob();
    }

    private static String getJobStateOnScreen() {
        MainFrame mainFrame = MainFrame.get();
        return mainFrame == null || mainFrame.getJobTab() == null ? null
                : mainFrame.getJobTab().getJobStateName();
    }
}

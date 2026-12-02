package com.huskar_t;

import com.hivemq.extension.sdk.api.ExtensionMain;
import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.extension.sdk.api.parameter.ExtensionInformation;
import com.hivemq.extension.sdk.api.parameter.ExtensionStartInput;
import com.hivemq.extension.sdk.api.parameter.ExtensionStartOutput;
import com.hivemq.extension.sdk.api.parameter.ExtensionStopInput;
import com.hivemq.extension.sdk.api.parameter.ExtensionStopOutput;
import com.hivemq.extension.sdk.api.services.Services;
import com.hivemq.extension.sdk.api.services.intializer.InitializerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;

public final class IoTDBJDSLExtension implements ExtensionMain {
    private static final Logger log = LoggerFactory.getLogger(IoTDBJDSLExtension.class);

    private TelemetrySink sink;

    @Override
    public void extensionStart(@NotNull ExtensionStartInput input,
                               @NotNull ExtensionStartOutput output) {
        try {
            File home = input.getExtensionInformation().getExtensionHomeFolder();
            sink = new IoTDBJDSL(home.getAbsolutePath());
            if (!sink.connect()) {
                throw new IllegalStateException("Could not connect to the configured telemetry service");
            }
            InitializerRegistry registry = Services.initializerRegistry();
            IoTDBInboundInterceptor interceptor = new IoTDBInboundInterceptor(sink);
            registry.setClientInitializer((initializerInput, clientContext) ->
                    clientContext.addPublishInboundInterceptor(interceptor));
            ExtensionInformation info = input.getExtensionInformation();
            log.info("Started {}:{}", info.getName(), info.getVersion());
        } catch (Exception e) {
            if (sink != null) {
                sink.close();
                sink = null;
            }
            log.error("Extension startup failed", e);
        }
    }

    @Override
    public void extensionStop(@NotNull ExtensionStopInput input,
                              @NotNull ExtensionStopOutput output) {
        ExtensionInformation info = input.getExtensionInformation();
        log.info("Stopped {}:{}", info.getName(), info.getVersion());
        if (sink != null) {
            sink.close();
            sink = null;
        }
    }
}

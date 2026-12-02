package com.huskar_t;

import com.hivemq.extension.sdk.api.annotations.NotNull;
import com.hivemq.extension.sdk.api.async.Async;
import com.hivemq.extension.sdk.api.async.TimeoutFallback;
import com.hivemq.extension.sdk.api.interceptor.publish.PublishInboundInterceptor;
import com.hivemq.extension.sdk.api.interceptor.publish.parameter.PublishInboundInput;
import com.hivemq.extension.sdk.api.interceptor.publish.parameter.PublishInboundOutput;
import com.hivemq.extension.sdk.api.packets.publish.ModifiablePublishPacket;
import com.hivemq.extension.sdk.api.services.Services;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public final class IoTDBInboundInterceptor implements PublishInboundInterceptor {
    private static final Logger log = LoggerFactory.getLogger(IoTDBInboundInterceptor.class);

    private final TelemetrySink sink;

    public IoTDBInboundInterceptor(TelemetrySink sink) {
        this.sink = sink;
    }

    @Override
    public void onInboundPublish(@NotNull PublishInboundInput input,
                                 @NotNull PublishInboundOutput output) {
        Async<PublishInboundOutput> asyncOutput = output.async(Duration.ofSeconds(10), TimeoutFallback.FAILURE);
        CompletableFuture<?> task = Services.extensionExecutorService().submit(() -> {
            ModifiablePublishPacket packet = output.getPublishPacket();
            try {
                Optional<ByteBuffer> payload = packet.getPayload();
                if (payload.isPresent()) {
                    ByteBuffer bytes = payload.get().duplicate();
                    byte[] content = new byte[bytes.remaining()];
                    bytes.get(content);
                    String text = new String(content, java.nio.charset.StandardCharsets.UTF_8);
                    if (!text.isEmpty()) {
                        sink.saveData(packet.getTopic(), text);
                    }
                }
            } catch (Exception e) {
                log.error("Could not store the published payload", e);
            }
        });
        task.whenComplete((ignored, throwable) -> {
            if (throwable != null) {
                log.error("Payload processing failed", throwable);
            }
            asyncOutput.resume();
        });
    }
}

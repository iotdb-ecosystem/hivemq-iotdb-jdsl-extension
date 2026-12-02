package com.huskar_t;

public interface TelemetrySink {
    boolean connect();

    boolean saveData(String topic, String payload);

    void close();
}

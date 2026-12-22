package com.cloud.framework.starter.outbox.persistence;

import com.cloud.framework.message.integration.IntegrationEvent;
import java.io.IOException;

/** Application-owned, side-effect-free reader for one exact persisted class name. */
public interface HistoricalEventReader {
    String eventClassName();

    /** Restore the original event identity and occurrence time. Do not regenerate either. */
    IntegrationEvent read(String payload) throws IOException;
}

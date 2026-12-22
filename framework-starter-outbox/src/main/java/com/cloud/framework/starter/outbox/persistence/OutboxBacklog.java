package com.cloud.framework.starter.outbox.persistence;

import java.time.Instant;

/** Committed batch counts and oldest pending creation time, read without loading payloads. */
public record OutboxBacklog(long pending, long publishing, long failed, Instant oldestPending) {}

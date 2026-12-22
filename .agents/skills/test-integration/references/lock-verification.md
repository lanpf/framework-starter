# Distributed Lock Verification Rules

## Lock integration

- **TEST-LOCK-INTEGRATION-001** **[REQUIRED][TOPIC]** — Use real Redis in the smoke-test phase to verify exclusion, acquisition failure, exceptional release, lease or renewal, and namespace isolation.
- **TEST-LOCK-CORRECTNESS-001** **[REQUIRED][TOPIC]** — Exercise concurrent writes with the lock bypassed or expired. Verify the actual invariant, such as a single creation or a nonnegative balance after conditional updates.

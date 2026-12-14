package com.apt.server;

import com.fasterxml.jackson.databind.JsonNode;

// Implement as a Spring bean once the team's CRDT types are available.
public interface CrdtAdapter {

    // Serialize all blocks, characters, identifiers, ordering, tombstones and formatting.
    String emptyState();

    // Work on a detached copy. Validate identity, dependencies and duplicates using
    // the team's operation types. Return null for duplicates, reject invalid input
    // with IllegalArgumentException, and never publish or cache uncommitted changes.
    Result apply(String state, JsonNode operation, String sessionId, String userId);

    record Result(String state, JsonNode acceptedOperation) {}
}

# ADR-001: Synchronize the shared indexer

## Context

Each record must add its line count to the total and increase the file count for its extension by one. 
After the workers finish, both values must match a sequential calculation. 
A snapshot during processing should also show consistent statistics.

## Options

### One private lock (chosen)

Use the same lock for both updates and for taking a snapshot. 
Only one thread can change the shared statistics at a time, so no update is lost and the snapshot is consistent.
The downside is that threads must wait for the lock, and copying the map also takes time under the lock.

### AtomicLong and a synchronized map

Replace the line counter with `AtomicLong` and update it using `addAndGet()`. 
Keep the synchronized map updates and protect map copying with the same map lock.
Atomic operations prevent lost updates without locking the line counter. 
This guarantees a correct final result after all workers join.
However, updating the line counter and updating the map are two separate operations. 
A concurrent snapshot can observe the updated line count before the corresponding file count is updated.
This option is sufficient when statistics are only needed after all workers finish. 
It may reduce lock contention, but atomic operations on a shared counter also have a cost.

### AtomicReference with immutable state

Store both the line count and the map in a single immutable state object, held by an `AtomicReference`. 
Each record creates a new state and updates the reference using an atomic operation.
This prevents lost updates and provides a consistent snapshot because both fields are updated together.
The downside is that each record creates a new state object and a new version of the map. 
Under contention, failed CAS attempts may repeat this work, increasing memory allocation and garbage collection costs.

### Local statistics for each worker

Each worker counts its own lines and extensions without sharing its counters. 
After all threads join, the main thread merges their results.
This avoids locking on every record and gives a correct final result if each worker is merged exactly once.
It needs extra storage and a merge step. 
A consistent snapshot during processing would need more coordination, 
and the current shared-indexer interface would be harder to keep.

## Measurements

See [Measurements](../README.md#measurements).

The median for given with eight threads was 24.175 ms. Fixed with eight threads took 21.497 ms, 
about 11.08% less time, but the original result was incorrect in all five measurements.
Fixed with one thread took 9.145 ms. The scaling result was 0.425x, 
so using eight threads did not improve performance in this experiment.
The other synchronization options were not benchmarked, 
so their performance cannot be directly compared with the chosen solution.

## Decision

Keep one private lock. It is simple, 
keeps the existing methods and guarantees both correct final statistics and consistent snapshots during processing.
AtomicLong would fix the original lost update, but it would not make both statistics updates atomic together. 
AtomicReference would provide a consistent state but would require additional object and map allocations. 
Local statistics could reduce contention, 
but they would require a separate merge step and changes to how workers interact with the indexer.
The chosen solution provides the required correctness with minimal changes to the original implementation. 
Its main limitation is lock contention, which can reduce performance when several threads perform small operations on shared state.
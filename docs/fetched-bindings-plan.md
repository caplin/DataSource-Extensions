# Plan for Fetched bindings

[ADR 0004](adr/0004-a-fetched-binding-reads-again-for-each-late-peer.md) gives the design. This plan gives the order of the
work and the tests. Remove this file when the work is complete.

## Order

1. Add `Version`, the comparison and the batching helper to `datasourcex-util`.
2. Add the Fetched mode to the `Binder` and to the three generated APIs.
3. Add `Fetched<T>` and `FetchedContainer<T>` to the Spring starter.
4. Add `x-datasource.fetched` to application-apis.
5. Use the mode for the house client trades in caplin-one. This step adds a version counter to each deal, sends the counter
   with the live deal updates and enables `inListPadding` in jOOQ.

## Tests against a real Liberator

The tests use `LiberatorContainerExtension`. One adapter connects to two Liberators, and the second Liberator is the late
peer. The tests are in a new `integrationTest` suite in `reactive/datasource/kotlin`.

| Case | Expected result |
|---|---|
| The second Liberator subscribes late | `fetch` runs again, and the late client receives the latest value |
| A change arrives while a fetch is in progress | Neither client receives the older result |
| A fetch returns an out-of-date Version | The library fetches again, and the late client receives the newer value |
| A Row is removed while a fetch is in progress | The Row stays removed on both Liberators |
| A newer value leaves out a field | The field clears on both Liberators, for records and JSON |
| A fetch throws, or passes the timeout | The client receives NotFound. At the timeout, the fetch is cancelled. |
| The last peer discards during a fetch | The fetch is cancelled |
| A Liberator disconnects and connects again | The library fetches its Rows again |

- The reconnection test needs a fixed port or a proxy, because a restarted container receives a new port.
- The Spring suite adds a late-peer test with two Liberators.
- application-apis adds a test of a generated Fetched Binding with `datasourcex-kotest`.
- The CI of this repository has no container runtime. Run these suites locally, as `AGENTS.md` says.

The Version comparison and the batching helper have unit tests with virtual time.

## Measurement

An on-demand test serves a Container of 50,000 Rows in each mode. It records the heap of the adapter, and the number of
queries when the second Liberator connects.

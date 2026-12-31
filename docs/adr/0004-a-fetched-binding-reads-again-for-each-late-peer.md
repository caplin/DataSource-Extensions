# A Fetched binding reads the source again for each late peer

An Active binding uses the caching publisher of the DataSource SDK. The publisher keeps the latest value of each
requested Subject, and sends that value to a peer that requests the Subject later. An Active container also keeps the
latest value of every Row, requested or not. In production, a Container can hold about 50,000 Rows. When a database
holds the same data, these copies are a second copy in the heap of the adapter.

We add a second mode, **Fetched**. A Fetched binding keeps the Version of each requested Subject and discards the value.
When a late peer requests the Subject, the library fetches the value again. The adapter selects the mode for each
binding. **Cached** stays the default, because a source such as a live price cannot supply its latest value again.

## The source

The adapter supplies these functions:

- `keys` reads the keys of a Container, with their Versions. Only a Container has this function. Its `ContainerQuery`
  parameter holds the filter, the order and the limit.
  [ADR 0005](0005-a-refined-container-is-filtered-and-sorted-in-the-adapter.md) describes these values.
  It returns `ContainerKeys.Rows`, or `ContainerKeys.Empty` with a message to show, for example for a search that finds too
  many Rows. This result is a return value and not an exception, because the search did not fail.
- `fetch` reads the current value of one Subject or Row, with its Version.
- `changes` is a stream of changes. Each change carries the full value and its Version. The changes of a Container are
  `RowEvent`s with their Versions, because a Cached Container also uses `RowEvent`.

The library subscribes to `changes` before it calls `keys` or `fetch`. The library therefore receives a change that
arrives during a read. The library keeps the keys of a Container in memory, because it calculates insertions and removals from them. While a
fetch of a removed Row is in progress, the library keeps the Version of the removal. A late result then leaves the Row
removed.

## Versions

A **Version** holds one or more `Long` values, one for each source that contributes to the published value. The library
compares a new Version with the last published Version:

| New Version | Action |
|---|---|
| All parts are equal or higher, and at least one is higher | Publish to all peers |
| Identical | Publish only to the peers that wait for a first value |
| All parts are equal or lower, and at least one is lower | Discard the value. Fetch again if a peer waits. |
| Some parts are higher and some are lower | Discard the value. Fetch again if a peer waits. |

The adapter must obey these rules:

- Each part strictly increases with each write. A timestamp in milliseconds is unsafe, because two writes can share a
  millisecond.
- The parts cover all the data in the value that can change it.
- Each part tracks the same source for the lifetime of the key.
- `changes` later emits a value that contains every change. The library can then discard a mixed Version safely.

A value that breaks a rule stays in a Cached binding.

## Publication and failure

- The library uses the `CompatibilityPublisher` of the SDK. This publisher reports each new peer and the discard of each
  peer. `ActivePublisher` reports only the last discard. The SDK documentation recommends `ActivePublisher` for general
  use.
- Every message is an Image. The SDK sends an Image to the peers that wait and to the peers that already have a value. A
  change that arrives before the result of a fetch therefore serves the late peer.
- The adapter makes any retry. The library does not repeat a fetch that failed.
- When `fetch` returns `null` and every peer waits for a value, the library publishes NotFound.
- When a supplier, `keys`, `fetch` or `changes` throws, the library publishes Unavailable. The value can exist, so
  NotFound would be incorrect. The adapter can throw a `SubjectException` to name another error, such as ReadDeny.
- When a fetch for a late peer throws or returns `null`, the peers that have a value keep it. The late peer waits for a
  change or a later fetch. At its request timeout, the Liberator of the late peer sends an error to its clients and
  discards the Subject.
- A peer can miss a change while a Container is closed. When the Container opens again, the library fetches each such Row.
  When that fetch throws or returns `null`, the library publishes the error to all the peers, because their value is out
  of date.
- The library sets no time limit on `fetch`. It cancels the fetch when the last peer that waits discards the Subject.

## Batches

`fetch` takes one key, and the library starts it for each request. A helper in `datasourcex-util` collects the keys that
arrive in a window and reads them together. By default, the window is 10 ms and a batch holds at most 500 keys. The
adapter chooses whether to use the helper, and sets any limit on concurrent queries.

## Spring

A handler method returns `Fetched<T>` or `FetchedContainer<T>`. The return type selects the mode, as `ContainerEvent`
selects a Container. Spring calls the method for the first request. A late peer causes only a new `fetch`.

## Considered options

- **Run the supplier again for each late peer.** The library would restart a stream for all peers, and an adapter could not
  combine the queries.
- **One Flow whose first event is the current value.** The library would open the Flow again for each late peer, and
  would drop its subscription to the changes. A Flow that has only changes has the same type, but leaves the late peer
  without a value.
- **Batch in the library.** One failed query would publish an error for up to 500 Subjects.
- **A fetch timeout in the library.** The Liberator already has a request timeout. A timeout in the library would publish
  an error to the peers that have a value, because the SDK sends an error to all the peers of a Subject.
- **Send a key in `changes` and fetch its value.** Each update would cost a query.
- **Use `VersionedMapEvent` for the changes of a Container.** The stores emit this type. An adapter that changes a Container
  from Cached to Fetched would then replace each `RowEvent`.
- **Order a composite Version part by part.** `(2,1)` would replace `(1,2)`, and the second source would go back in time.

## Consequences

- `FetchedMeasurement` serves 50,000 JSON Rows of 60 fields to two Liberators, each with a window of 500 Rows. The adapter
  used 463 MiB of heap in Cached mode and 19 MiB in Fetched mode. The second Liberator caused two
  or three queries.
- The library sends each JSON update whole. The SDK calculates a JSON patch from a cached value, and a Fetched binding keeps only the Version.
- After a failed fetch, a late peer waits for the request timeout of its Liberator. In a test Liberator, this timeout was
  10 seconds.
- Cancellation stops the coroutine or the `Publisher`. A blocking JDBC query can continue. The documentation therefore
  recommends a query timeout that is shorter than the request timeout of the Liberator. A fetch for a Row that missed a
  change depends on the query timeout, because the peers of the Row already have a value.
- The `version` of `Versioned` and `VersionedMapEvent` changes from `Long` to `Version`. This change breaks the public
  API, so the release is 4.0.0.
- Containers that hold the same Rows can share a Subject through a Mapping. A Mapping is the only way to share these Rows.

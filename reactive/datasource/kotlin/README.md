# Module datasourcex-kotlin

Provides an API for binding Kotlin Coroutines, i.e. [suspending functions](https://kotlinlang.org/docs/composing-suspending-functions.html) and [Flow](https://kotlinlang.org/docs/flow.html), to subjects and channels provided by [Caplin DataSource](https://www.caplin.com/developer/caplin-platform/datasource/).

@see com.caplin.integration.datasourcex.reactive.kotlin.bind  
@see com.caplin.integration.datasourcex.reactive.kotlin.Bind  

@sample samples.Samples.bind

## Fetched bindings

By default, an active binding keeps the latest value of each requested subject, and sends it to a peer that requests the
subject later. An active container also keeps the latest value of every row. When a database holds the same data, use
`fetchedPattern` in place of `pattern`. The binding then keeps only the version of each value, and reads the value again
for each late peer.

@sample samples.Samples.fetched

The adapter obeys these rules:

- Each write to a value gives it a newer [Version][com.caplin.integration.datasourcex.util.store.Version]. A database
  sequence is suitable. A timestamp is unsafe, because two writes can have the same timestamp.
- Each change holds the full value, and `changes` reports every write that `fetch` can read.
- The flow that `changes` returns subscribes to its source before it first suspends. A flow that subscribes in another
  coroutine, for example after `flowOn`, can lose a change.

When `fetch` throws, finds no value or passes the timeout, the binding publishes NotFound to all the peers of the subject.
The adapter owns any retry. Cancellation does not stop a JDBC query, so give the query a timeout that is shorter than the
timeout of the binding.

[batching][com.caplin.integration.datasourcex.util.batching] reads the rows that several peers or clients request at about
the same time in one query.

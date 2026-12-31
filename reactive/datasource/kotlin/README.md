# Module datasourcex-kotlin

Provides an API for binding Kotlin Coroutines, i.e. [suspending functions](https://kotlinlang.org/docs/composing-suspending-functions.html) and [Flow](https://kotlinlang.org/docs/flow.html), to subjects and channels provided by [Caplin DataSource](https://www.caplin.com/developer/caplin-platform/datasource/).

@see com.caplin.integration.datasourcex.reactive.kotlin.bind  
@see com.caplin.integration.datasourcex.reactive.kotlin.Bind  

@sample samples.Samples.bind

## Fetched bindings

By default, an active binding keeps the latest value of each requested subject, and sends it to a peer that requests the
subject later. An active container also keeps the latest value of every row. When a database holds the same data, use
the `fetched` or `fetchedContainer` block in place of `active` or `activeContainer`. The binding then keeps only the version of each value, and reads the value again
for each late peer.

@sample samples.Samples.fetched

The adapter obeys these rules:

- Each write to a value gives it a newer [Version][com.caplin.integration.datasourcex.util.store.Version]. A database
  sequence is suitable. A timestamp is unsafe, because two writes can share a timestamp.
- Each change holds the full value, and `changes` reports every write that `fetch` can read.
- The flow that `changes` returns subscribes to its source before it first suspends. A flow that subscribes in another
  coroutine, for example after `flowOn`, can lose a change.

When `fetch` throws or returns `null`, the result depends on the peers of the subject:

- When every peer waits for a value, `null` publishes NotFound, and an exception publishes Unavailable. To name another
  error, throw a [SubjectException][com.caplin.integration.datasourcex.reactive.api.SubjectException].
- When a peer already has a value, that peer keeps the value. The Liberator of each peer that waits sends an error to its
  clients at its request timeout.

The binding sets no time limit on `fetch`. When a Liberator reaches its request timeout, it discards the subject. The
binding cancels the fetch when no other peer waits for it. The adapter makes any retry. A JDBC query can continue after
cancellation. Give each query a timeout that is shorter than the request timeout of the Liberator.

`keys` receives a [ContainerQuery][com.caplin.integration.datasourcex.reactive.api.ContainerQuery]. The
query applies to a refined container and to a container with a limit. Other sources can ignore it.

[batching][com.caplin.integration.datasourcex.util.batching] reads the rows that several peers or clients request at about
the same time in one query.

`FlowStore.fetchedContainer` makes the source of a container from a store:

@sample samples.Samples.fetchedFromStore

## Refined containers

When the configuration of the binding calls `refine`, a peer can request an active container with a filter and an order. The binding calculates the
structure, and keeps it in order as the rows change.

@sample samples.Samples.refined

The request has the URL-encoded query parameters `filter` and `sort`:

```
/TRADES/X?filter=price%3E5&sort=price:number:descending,id:text:ascending
```

The table shows each filter before the URL encoding:

| Filter | Rows |
|---|---|
| `side=BUY`, `side!=BUY` | The text is equal, or different. |
| `price==5`, `price!==5` | The number is equal, or different. |
| `price>5`, `price>=5`, `price<5`, `price<=5` | The value is in the range. `text:side>B` compares text. |
| `client~^A`, `client#^a` | The regular expression matches a part of the value. `#` ignores the case of the letters. |
| `note!` | The row does not have the field. |
| `(side=BUY&price>5)\|note!` | `&` and `\|` have equal precedence. Use brackets to group the terms. |

In a JSON row, a field is a path such as `$.client.name`. In a field or a value, write a reserved character as an escape:

| Character | `@` | `(` | `)` | `&` | `\|` | `!` | `=` | `>` | `<` | `~` | `#` | `:` | `,` | `?` | `;` |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Escape | `@0` | `@1` | `@2` | `@3` | `@4` | `@5` | `@6` | `@7` | `@8` | `@9` | `@a` | `@b` | `@c` | `@d` | `@e` |

By default, a sort compares a field as the text or the number that the request names. `fieldTypes` declares another type
for a field. `FieldType.ordered` sorts the values in the order of a list. `FieldType.custom` sorts by a value that the
adapter calculates:

```kotlin
refine {
    fieldTypes =
        mapOf(
            "State" to FieldType.ordered("orderState", "New", "Working", "Filled", "Cancelled"),
            "Tenor" to FieldType.custom("tenor") { text -> daysIn(text) },
        )
}
```

The operators `<`, `<=`, `>` and `>=` use the same order. The declared type replaces the type in the request.
When the library knows neither type, a sort compares text.

A type can also decide the operators `=` and `!=` of a filter that names the type. With `FieldType.CURRENCY_PAIR`,
`currency_pair:Pair=EUR/USD` matches `EURUSD`. Without the name, `Pair=EUR/USD` matches only that text. To write a rule for
another type, use `matching`:

```kotlin
FieldType.custom("isin") { it.uppercase() }.matching { value, requested -> value.equals(requested, ignoreCase = true) }
```

When a regular expression needs too much time on a value, it matches no more values. The binding logs a warning.

The query of a container goes after the key in the subject of a row. For example, `/TRADES/X?day=1` has the row
`/TRADES/X-items/7?day=1`.

For a fetched container, `keys` receives the filter, the order and the limit. A source can use them in a database query.
These rules apply:

- The source returns every row that matches the filter. It can also return other rows.
- The source returns the values of `query.fields` for each row. The binding checks the filter and sorts the rows.
- The binding lists the first rows that match, up to the limit. When the source applies the limit in its query, it must
  also apply the whole filter and the order.

When a change makes a row match the filter, the row goes to the end that `insertAt` names. To put it in its own place, state
a `RowOrder` for each row, in `keys` and in `changes`. The lowest value is first:

```kotlin
val order = RowOrder(-createdMicros, leg) // The newest trade first, then its legs.
RowVersion(version, fields, order)
RowEvent.Upsert(key, row, order)
```

It also decides the order of rows that a sort leaves equal. A descending sort reverses it. It applies to each container,
with or without a filter and a sort. When a change states another value, the row moves.

Clients of the Refiner module request `/FILTER/TRADES/X?filter=(price>5);sort=price:number:descending`. The `select`
function of StreamLink creates the same subject. To serve these clients, set `refinerPrefix` to `/FILTER`.
A mapping has the same setting. Use it to give several users one refined container, and add the `queryParameters` of the
request to the target. The Liberator
must route these subjects to this DataSource before the Refiner module.

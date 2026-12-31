# A Refined container is filtered and sorted in the adapter

A client can filter and sort a Container with the Refiner module, which runs in Transformer. Refiner requests every Row
of the Container and keeps the Rows in memory. For a Fetched container, these requests cause a fetch of every Row.

We add a block of settings, `refinement`, to an Active container. A peer can then request the Container with a filter and an order,
and the library calculates the structure. The setting is available for Cached and Fetched containers. The Rows keep their
Subjects. The structures of a Container therefore share the Rows.

## The request

The refinement is in the query of the Subject of the Container, in the URL-encoded parameters `filter` and `sort`. The
Subject `/TRADES/X?filter=price%3E5&sort=price:number:descending` is an example. The other parameters of the query belong
to the Container. Each different Subject has a separate structure. The structure closes when its last peer discards it.

The filter has the syntax of Refiner, which includes a JSON path such as `$.client.name`. A comma separates the keys of
the sort. The library has no equivalent for the grouping, aggregation and mapping of Refiner.

Clients of Refiner, and the `select` function of StreamLink, request `/FILTER/TRADES/X?filter=(price>5);sort=…`. This
Subject is not URL-encoded. When `refinerPrefix` is `/FILTER`, the library maps such a Subject to the equivalent Subject
of the Refined container. A mapping leaves one format for the parser of the Subjects. A request for a function that the
library does not have receives NotFound.

## The structure

- The library checks and sorts every Row, even when the source sorted the Rows. A database can compare text and numbers
  differently from the library, and the library finds the place of a later change with a binary search.
- Each change is compared with the filter and the order. The Row then joins, moves or leaves. The library does not query
  the source for a change.
- `limit` returns the highest number of Rows of a structure when it opens. The library calls the function for each
  structure. A change can insert more Rows. When a Row leaves, the library does not query the source for a replacement.
- `RowOrder` states the place of a Row, as numbers. It decides the order of equal Rows, and the order of a request without a
  sort. A descending sort reverses it, as in Refiner. A Row that starts to match the filter goes to that place. Without
  it, a Fetched container puts such a Row at an end, because the Row is new to the structure. We removed a list of default
  sort keys. It needed a published field, and a descending sort did not reverse it.
- `fieldTypes` names the type of each field. A sort, and the operators `<`, `<=`, `>` and `>=`, compare a decimal, a date,
  a time or a duration by value. The other operators compare text. Refiner does the same.
- An adapter can declare a type for `fieldTypes`. `FieldType.ordered` lists the values in order, such as the states of an
  order. `FieldType.custom` calculates a value to compare, such as the number of days in a tenor. The declared type of a
  field replaces the type in the request. When the field has no declared type and the library does not know the type in
  the request, the sort compares text. This replaces the sorting algorithms in the configuration of Refiner.
- `FieldType.matching` gives a type a rule for `=` and `!=`. The rule applies when the filter names the type, such as
  `currency_pair:Pair=EUR/USD`. Without the name, the operators compare the exact text. Refiner does the same.
  `FieldType.CURRENCY_PAIR` has the rule of Refiner for currency pairs. An adapter must declare it for a field, because the rule does not suit each product.
- When one search of a regular expression reads more than 1,000,000 characters, the expression matches no more values.
  Without this limit, one request can stop the binding for all the peers.
- A filter has at most 1,000 terms. The library refuses a longer filter, because the library and the source read the
  parts of a filter with recursive functions.
- The structures of a Container share the parsed form of a JSON value. The parse takes longer than the filter.
- The query of a Container goes after the key in the Subject of a Row. A namespace ignores the text after the `?`.

## The source of a Fetched container

`keys` receives a `ContainerQuery` with the filter, the sorts and the limit. The source can use it in a database query.
The library calls `keys` once for each structure. The source returns the Version of each Row, and the values of the fields
that the query names.

The source can return Rows that do not match the filter, but must return every Row that matches. The library lists the
first Rows that match, in the order that the source returns them, up to the limit. A source that uses the limit in its
query must therefore apply the filter exactly, and must sort the Rows.

## Publication

The library keeps each structure and publishes it with the `CompatibilityPublisher`. This applies to every Container,
including a Cached container without a refinement. The `CachingPublisher` adds an element to its cache when the element is
inserted. When a Row moves, the cache then holds the element two times, and a late peer receives both. A Cached container
still publishes the values of its Rows with the `CachingPublisher`, which sends a JSON patch when the patch is smaller.

The library collects changes into a batch and publishes it at a pause of `structureDebounce`, or after one second. When a
batch changes at least 1,000 Rows and an eighth of the structure, the library sorts the Rows once and publishes an image.
A message holds at most 65,535 elements. A larger structure is an image and the messages that add the other Rows.

A mapping can change its target to a Container that Liberator already has. Liberator then adds the new Rows to the Rows of
the previous target. The library therefore publishes an empty image for the source of the mapping before the new target.
It does this only for a Container that the same `bind` call binds, because the source of a record cannot receive a
Container.

`RefinementBenchmark` measures the filter, the sort and the changes. Run it with
`./gradlew :reactive:datasourcex-reactive-core:jmh -PjmhIncludes=RefinementBenchmark`.

## Considered options

- **A separate prefix or pattern for the refined Subjects.** The library would need a rule that changes a refined Subject
  into the Subject of its Container. The object maps and the permissions of the Container would not apply.
- **Query the source again for each change.** Each update would cost a query for each open structure.
- **Pass the text of the filter to the source.** Each adapter would need a parser for the syntax of Refiner.
- **Trust the order of the source.** The library would have to check that the order agrees with its comparison. A sort of
  Rows that are already in order costs about the same as that check.

## Consequences

- A sort on a value that changes often publishes a change of the structure for each move, at the rate that
  `structureDebounce` allows.
- A structure of a Fetched container keeps the Version and the position of each Row that it read.
- A Container that serves many different filters has a structure in memory for each open Subject.
- In the Spring starter, a `BindingSettings` bean refines the container of a handler method. An annotation cannot hold the
  settings, because some of them are functions.

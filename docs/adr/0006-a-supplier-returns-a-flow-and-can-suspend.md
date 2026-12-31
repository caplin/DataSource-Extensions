# A supplier returns a Flow and can suspend

A binding calls a supplier for each requested Subject. The supplier returns the source of the data. An adapter often
reads something before it can create the source, such as the permissions of the user. A supplier that cannot suspend
must put this work in a `flow { emitAll(…) }` block.

In the Kotlin API, the suppliers of active, container, mapping and channel bindings are suspending functions that return
a `Flow`. The Java APIs keep the functional interfaces, such as `RequestSupplier`, because Java cannot implement a
suspending function.

## Considered options

- **A supplier that emits into a `FlowCollector`**, such as `pattern("/X") { emit(value) }`. Rejected for these reasons:
  - Many suppliers already have a `Flow`, and would have to write `emitAll`.
  - A supplier that uses `channelFlow` or `callbackFlow` cannot emit into the collector from another coroutine.
  - The Java APIs have no equivalent.

## Consequences

- When a supplier throws or returns a `Flow` that throws, the peer receives Unavailable, or the error
  that a `SubjectException` names. When the `Flow` ends, the peer receives NotFound.
- The binding cancels a suspended supplier when the last peer discards the Subject.
- A Container opens empty when its supplier suspends for longer than the debounce time of the structure.
- A one-way channel keeps one message from the client while its supplier is suspended.
- The `changes` function of a Fetched binding cannot suspend. The binding must subscribe to the changes before it reads
  a value. Suspension would let the binding miss a change.

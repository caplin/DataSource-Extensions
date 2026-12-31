# The string form of a subject has the type `PathAndQuery`, and a variable has the name of its type

Across both product lines (`datasourcex` and `sl4jx`), the string form of a subject has a type:

- **`PathAndQuery`** is the string by which a peer requests a subject, with its query. DataSource identifies a request by
  this string. A reply must use the string without a change.
- **`Path`** is the part before the `?`. A namespace matches this part, and extracts the path variables from it.

These types are plain classes, as [ADR 0003](0003-no-data-classes-in-public-api.md) says. Java implements some of
the functions that take them.

The core module has two internal types. `ContainerPath` is the identity of a Container. It leaves out the filter and the
sort of a request, and sorts the query parameters by name. `RowPath` is the path of a Row.

A variable, parameter or property has the name of the type that it holds. The name is `path` for a `Path` or an
`PathAndQuery`, and `subject` for a `Subject`. The convention applies to public code, internal code and the code that
`buildSrc` generates. Method names describe an operation, for example `getSubject(subject: Subject)`.

## Query parameters

`Subject.path` writes the query parameters in the order of their names, and so does the TypeScript client. A receiver
must not rely on this order, because another client can send a different order.

- Two orders of the same parameters are two different requests. The library replies to each with its own `PathAndQuery`.
- Two orders of the same parameters name the same Container. Both structures share its Rows.

## Consequences

- Version 4.0 changes the types of public members, such as `BroadcastEvent.path`, from `String`.
- The parameters of the DataSource SDK keep the name `subject` and the type `String`. The library converts them at that
  boundary.

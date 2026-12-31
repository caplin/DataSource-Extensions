# Migration guide

## 3.5 → 4.0

### Paths

The string form of a subject has the type `PathAndQuery`. The part before the `?` has the type `Path`.

- `Subject.path`, `BroadcastEvent.path`, and the `path` of the `sl4jx` events `Added` and `Removed` are a
  `PathAndQuery`. Use `path.value` or `path.toString()` for the text.
- `BroadcastEvent` keeps a constructor that takes the path as a `String`.
- `AntPatternNamespace.extractPathVariables` and `extractPathParameters` take a `Path`. `extractQueryParameters` takes a
  `PathAndQuery`.

### Suppliers

- In the Kotlin API, a supplier is a suspending function in place of a `RequestSupplier`, a `ChannelRequestSupplier` or
  a `ChannelSupplier`. A lambda needs no change. Replace `RequestSupplier { … }` with a lambda.
- `PathSupplier`, `PathVariablesSupplier`, `PathVariablesChannelSupplier` and the functions that take them are removed.
  Use the `path` and the `pathVariables` of the request.
- `BroadcastEvent.subject` is removed. Use `path`.
- `toFlowMapIn` is removed. Use `flowMapIn`.

### Object mappings

`objectMappings` and `AntPatternNamespace.getObjectMap` take an `ObjectMappingToken` in place of a `String`:

```kotlin
objectMappings = mapOf("username" to ObjectMappingToken.USER_ID)
```

The `IngressToken` constants of the Spring starter do not change.

`DataSourceSettings` is removed. Give `decodeUsernameObjectMappings` to `bind` or `Bind.using`. The Spring property
`caplin.datasource.decode-username-object-mappings` does not change.

### Requests

- `Request` and `ChannelRequest` have a new property and constructor parameter, `requestedPath`. It is the path with
  the encoding that the peer sent. The `path` of the request has the encoding of the library.
- `pathVariables` is a `Map` in place of a `LinkedHashMap`. The entries keep the order of the pattern.

### Errors

When a supplier, its `Flow`, `keys` or `fetch` throws, the peers receive `Unavailable` in place of `NotFound`. A `Flow`
that ends, and a `fetch` that returns `null`, still send `NotFound`. An adapter that throws because a subject does not
exist must name the error:

```kotlin
throw SubjectException(SubjectError.NotFound)
```

### Query parameters

When a client requests an active subject with query parameters that are not in the order of their names, the binding
sends a mapping to the sorted subject. The Liberator then requests that subject. The library calls the supplier once for
all the orders of the same parameters. Channels do not change.

### Containers

- `ContainerEvent` has a new subtype, `Empty`. It removes the rows and shows a message. Add it to each `when` that lists
  the subtypes.
- The query of a container goes after the key in the subject of a row: `/TRADES/X-items/7?day=1`.

### Versions

A version holds one number for each source of a value. `Versioned.version`, `VersionedMapEvent.version` and the
results of `StoreWriter` change from `Long` to `Version`.

- `Versioned`, `VersionedMapEvent.Upsert` and `VersionedMapEvent.Removed` keep a constructor that takes a `Long`.
- `FlowStore` and `AsyncFlowStore` have a new function, `getVersioned`. A class that implements one of them must supply it.
- In a `StoreWriter`, return `Version(number)` from `write`, `writeAll` and `delete`.
- In place of `a.version > b.version`, use `a.version.isNewerThan(b.version)`.
- In JSON, a version with one number is a number. A version with several numbers is an array.
- Version 4.0 changes the Fory form of `VersionedMapEvent`. Upgrade the applications that exchange it at the same time.

### Lifecycle

- The bindings of a `LifecycleDataSource` now end when it stops. `stop()` and `close()` stop the connections, then cancel
  the suppliers and their flows. The bindings of another `DataSource` run until the process ends.
- `LifecycleDataSource` has a new property, `bindingScope`. A class that implements the interface must supply it.

### Logs

`KLogger` and `getLogger` are deprecated. Use `io.github.oshai:kotlin-logging-jvm`. The log events of the libraries have
fields, such as `path`. `LogField` lists their names.

While a supplier, its `Flow`, or a function of a `Fetched` source runs, the MDC has the requested path as `path`. The
log events of the adapter can then show it, for example with `%X{path}` in a Logback pattern. Code that the adapter
starts in another coroutine scope or on another thread does not have the value.

## 2.x (Spring Boot 3.5) → 3.x (Spring Boot 4.0)

Version `3.x` targets **Spring Boot 4.0** and makes **Jackson 3** (`tools.jackson.*`) the default
JSON binding, matching Spring Boot 4's own default. To stay on Spring Boot 3.5, remain on the
[`2.x` line](./README.md#compatibility) (branch `springboot-3.5.x`).

### Prerequisites

- Spring Boot **4.0.x**
- Kotlin **2.2.21+**
- JDK **17+** (unchanged)

### 1. Bump the dependency

```kotlin
dependencies {
    implementation("com.caplin.integration.datasourcex:spring-boot-starter-datasource:3.+")
    // or, for the reactive / util modules:
    implementation("com.caplin.integration.datasourcex:datasourcex-kotlin:3.+")
}
```

### 2. Jackson 3 is now the default

Spring Boot 4 auto-configures a Jackson 3 `tools.jackson.databind.ObjectMapper`, and the starter
wires a Jackson-3-backed `JsonHandler` onto the DataSource by default. For most applications no
change is required — plain POJOs serialize as before.

If you registered **custom Jackson 2 modules, serializers, or `ObjectMapper` customizers**, port them
to Jackson 3. See the
[Jackson 3 release notes](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.0).

### 3. Keeping Jackson 2 (optional)

To keep using Jackson 2 for DataSource JSON, add Spring Boot's (deprecated) Jackson 2 module and
define your own `JsonHandler` bean. The starter's handler is `@ConditionalOnMissingBean`, so yours
takes precedence:

```kotlin
// build.gradle.kts
implementation("org.springframework.boot:spring-boot-jackson2")
```

```kotlin
import com.caplin.datasource.messaging.json.JsonHandler
import com.caplin.integration.datasourcex.util.SimpleDataSourceFactory
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.context.annotation.Bean

@Bean
fun dataSourceJsonHandler(objectMapper: ObjectMapper): JsonHandler<*> =
    SimpleDataSourceFactory.createJackson2JsonHandler(objectMapper)
```

Outside Spring, `SimpleDataSourceFactory.createDataSource(...)` now defaults to the Jackson 3
handler; pass `SimpleDataSourceFactory.defaultJackson2JsonHandler` (or your own) explicitly to keep
Jackson 2. On the `3.x` line the Jackson 2 artifacts are `compileOnly` in `datasourcex-util`, so add
them to your own classpath if you use the Jackson 2 helpers directly.

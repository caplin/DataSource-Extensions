# DataSource-Extensions

The domain language for a library that wraps Caplin's DataSource SDK with reactive APIs. Terms fall into two groups: concepts inherited from the Caplin DataSource network, and the binding vocabulary this library coins on top of it.

## The DataSource network

**Subject**:
A hierarchical path identifying a resource clients can subscribe to, e.g. `/fx/gbpusd`.
_Avoid_: topic, channel (a Channel is a distinct concept), endpoint

**Path**:
The string form of a Subject without its query, e.g. `/fx/gbpusd`. A Namespace matches a Path.

**Path and query**:
The string by which a Peer requests a Subject, with its query, e.g. `/fx/gbpusd?tenor=1M`. A sender writes the query parameters in the order of their names. A receiver must accept any order.
_Avoid_: subject string, full path, exact path (an exact pattern is a different concept)

**Liberator**:
The Caplin gateway clients connect through. It routes messages, authenticates, and applies object-maps at subscription time.

**Peer**:
A DataSource participant connected to the Liberator — typically a Service providing data. This library runs as a peer. A new peer connection triggers cache replay for Broadcasts.
_Avoid_: node, client (a Client is a distinct concept)

**Client**:
An end-user application that connects to the Liberator via StreamLink and subscribes to Subjects. This library never talks to a Client directly — the Liberator sits between them.
_Avoid_: subscriber, browser

**Service**:
A named data publisher this library registers with the Liberator. It owns the discard timeout, throttle time, and remote-label settings for the Subjects it serves.

**Namespace**:
An Ant-style pattern (`*`, `**`, `{var}`) that matches a set of Subjects and extracts path variables from them.
_Avoid_: subject pattern, glob

**Object mapping**:
A placeholder-to-token substitution the Liberator applies to a Subject at subscription time (e.g. mapping `%u` to the requesting user's id).

**Object mapping token**:
The text that the Liberator replaces with a value of the session, e.g. `%u` for the username.
_Avoid_: placeholder (the name in the Namespace that the token fills)

## Binding

**Bind**:
To wire a source of data to a Namespace so the library serves it over DataSource. The four binding shapes below are the core vocabulary.

**Active**:
A binding that serves a Subject on demand. The peers of a Subject share one subscription to the source. The subscription starts with the first request and ends when the last peer discards. An Active binding is Cached or Fetched.
_Avoid_: on-demand, pull, request-response

**Active container**:
An Active binding for a Container: it serves the structure (which Rows exist) as a stream of changes; peers request each Row separately.

**Cached**:
The default mode of an Active binding or Active container. The library keeps the latest value of each Subject and sends it to a late peer. Separate from a cached Broadcast.

**Fetched**:
The mode of an Active binding or Active container in which the library keeps only the Version of each Subject. The library reads the value from the source again for each late peer.
_Avoid_: uncached (the Liberator still caches), pass-through

**Refined**:
Describes an Active container that a peer can request with a filter and an order. The library calculates each structure and keeps it in order as the Rows change.
_Avoid_: filtered, sorted (each names only half of the function), Refiner (the Transformer module)

**Late peer**:
A peer that requests a Subject while another peer already has it.

**Version**:
The position of a value in the history of its sources, as one number for each source. The library compares Versions to find the newer value. A value paired with its Version is Versioned.
_Avoid_: timestamp, revision

**Channel**:
A bidirectional binding — the peer both sends messages to and receives messages from the server over one Subject.
_Avoid_: two-way stream, socket

**Broadcast**:
A binding that publishes the same data to every connected peer at once, with no per-peer subscription. A cached Broadcast replays its last value to newly connected peers.
_Avoid_: fan-out, publish-all

## Data flavours

Every binding is served in one of three flavours, matching a DataSource wire format:

**Json**:
Data bound as a JSON object.

**Record**:
Data bound as a Record — a collection of key/value fields. Comes in GENERIC and TYPE1 record types.

**Mapping**:
Data bound as a Subject string that redirects the peer: the peer must re-request on the returned Subject.
_Avoid_: redirect, remap

## Containers

**Container**:
A DataSource collection of Rows addressed by one Subject. A peer requests the container to learn its structure, then requests each Row.
_Avoid_: table, list, grid

**Structure**:
The Rows that a requested Container lists, and their order. A Refined container has one structure for each filter and order that a peer requests.
_Avoid_: list (a List is a separate DataSource message type)

**Row**:
A single keyed entry in a Container, served at a Subject derived from the container's path.
_Avoid_: item, record (a Record is the unrelated data flavour), entry

**Image**:
A message flagged as a complete snapshot, as opposed to an incremental update (a delta) that follows it.
_Avoid_: snapshot, full refresh

## Spring surface

A plain Spring `@Controller` with `@MessageMapping` methods serves Subjects directly. The `@Data*` annotations below are specializations of those that expose extra DataSource behaviour.

**Data service**:
A `@DataService` — a `@Controller` specialization whose methods serve Subjects, adding Service-level settings such as the remote-label pattern and discard timeout.

**Data message mapping**:
A `@DataMessageMapping("/subject/{var}")` — a `@MessageMapping` specialization that binds one Subject pattern to a handler method and selects its data flavour (Json, Record, or Mapping).

**Ingress variable**:
A handler parameter, marked `@IngressDestinationVariable`, filled from a Subject path variable — optionally from a Liberator token such as the user id or session id rather than a literal segment.

# Module spring-boot-starter-datasource

This module provides a starter for integrating Caplin DataSource with your 
[Spring Boot](https://spring.io/projects/spring-boot) application, and integration with 
[Spring Messaging](https://docs.spring.io/spring-boot/docs/current/reference/html/messaging.html)
for publishing data from annotated functions.

This release compiles against Spring Boot ${springBootVersion} and its associated dependencies.

## Getting Started

Please see the [hands-on tutorial](https://github.com/caplin/DataSource-Extensions/tree/main/spring/docs/GUIDE.md), 
or the [code examples](https://github.com/caplin/DataSource-Extensions/tree/main/examples).

## Basic usage

The simplest way to get started is to configure either of the following properties in your application's 
`application.yaml` or `application.properties` and allow the autoconfiguration to take care of configuring and providing
a DataSource.

* To connect to another Peer directly, such as Liberator, specify: `caplin.datasource.managed.peer.outgoing`
* To connect via Discovery, specify: `caplin.datasource.managed.discovery.hostname`

Additional configuration options and their defaults can be seen in [com.caplin.integration.datasourcex.spring.DataSourceConfigurationProperties].

### Data that a database holds

By default, the starter keeps the latest value of each requested subject, and the latest value of every row of a container.
When a database holds the same data, return a `Fetched` or a `FetchedContainer`. The starter then keeps only the version of
each value. It calls the method for the first request, and calls `fetch` again for each peer that requests the subject later.

```kotlin
@DataMessageMapping("/trade/{id}")
fun trade(@DestinationVariable id: String): Fetched<Trade> =
    Fetched(fetch = { repository.load(id) }, changes = { repository.changes(id) })

@DataMessageMapping("/trades/{book}")
fun trades(@DestinationVariable book: String): FetchedContainer<Trade> =
    FetchedContainer(
        keys = { ContainerKeys.Rows(repository.versions(book)) },
        fetch = { id -> repository.load(id) },
        changes = { repository.bookChanges(book) },
    )
```

`keys` returns a `RowVersion` for each key, or `ContainerKeys.Empty` with a message to show in place of the rows. Its `ContainerQuery` parameter holds the limit and the refinement of a request. The method can ignore the parameter
when the container has no limit and is not refined.

In Java, `FetchedSources.fetched` and `FetchedSources.fetchedContainer` create these values from publishers. The rules for
versions, failures and timeouts are in the documentation of `datasourcex-kotlin`.

### Settings of a pattern

The annotations have the most frequent settings. For another setting, declare a `BindingSettings` bean with the pattern of
the method. This bean lets a client request the trades with a filter and an order:

```kotlin
@Bean
fun tradeSettings() =
    BindingSettings<FetchedContainerConfig>("/trades/{book}") {
        limit = { 500 }
        refine { defaultOrder = listOf(Sort("executedAt", FieldType.INSTANT, isDescending = true)) }
    }
```

The method decides the type of the configuration: `ActiveConfig`, `ActiveContainerConfig`, `FetchedConfig`,
`FetchedContainerConfig` or `ChannelConfig`. The application does not start when the type is incorrect, or when no method
has the pattern. The documentation of `datasourcex-kotlin` describes refined containers.

### Usernames in subjects

When a parameter has the annotation `@IngressDestinationVariable(IngressToken.USER_ID)`, it receives the username exactly
as Liberator sends it. Liberator sends the username without URL encoding.

If your usernames are already URL-encoded, set `caplin.datasource.decode-username-object-mappings` to `true`. The starter
then decodes each username.

## Advanced usage

For more advanced usage you can provide your DataSource configuration file by specifying the 
`caplin.datasource.provided.configuration-file` property, or you can provide your own DataSource Bean.

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.WildcardTypeName

/** Serves on demand, as [Active] and [ActiveContainer] do, but keeps only the versions of the values. */
internal class Fetched(private val isContainer: Boolean) : FunctionProvider {
    override fun invoke(
        binderProperty: PropertySpec,
        adapterProperty: PropertySpec,
        configClassName: ClassName,
        parameterClassName: ClassName,
        parameterTypeName: TypeName,
        publisherType: PublisherType,
    ): Functions {
        val kind = if (isContainer) "ActiveContainer" else "Active"
        return Functions(
            fetchedFunctions(
                binderProperty,
                adapterProperty,
                configClassName,
                MemberName(binderClassName, "bindFetched$kind${configClassName.simpleName}"),
                parameterTypeName,
                publisherType,
                isContainer,
            ),
        )
    }
}

/**
 * The functions of a Fetched binding or a Fetched container.
 *
 * The Kotlin API reads with suspending functions. The other APIs read with a publisher, which
 * supports cancellation.
 */
private fun fetchedFunctions(
    binderProperty: PropertySpec,
    adapterProperty: PropertySpec,
    configClassName: ClassName,
    bindFunction: MemberName,
    valueTypeName: TypeName,
    publisherType: PublisherType,
    isContainer: Boolean,
): List<FunSpec> {
    val configureParameter =
        ParameterSpec.builder("configure", configBlockClassName.parameterizedBy(configClassName))
            .defaultValue("ConfigBlock {}")
            .build()
    val isSuspending = publisherType == PublisherType.Kotlin
    val versioned = versionedClassName.parameterizedBy(valueTypeName)
    val keyVersions = MAP.parameterizedBy(STRING, rowVersionClassName)

    fun publisherOf(element: TypeName) =
        publisherType.className.parameterizedBy(
            if (publisherType.requiresProjection) WildcardTypeName.producerOf(element) else element,
        )

    fun requestSupplierOf(element: TypeName) =
        requestSupplierClassName.parameterizedBy(publisherOf(element))

    val keysParameter =
        ParameterSpec.builder(
                "keys",
                if (isSuspending)
                    LambdaTypeName.get(
                            receiver = requestClassName,
                            parameters =
                                listOf(
                                    ParameterSpec.builder("query", containerQueryClassName).build(),
                                ),
                            returnType = keyVersions,
                        )
                        .copy(suspending = true)
                else containerQuerySupplierClassName.parameterizedBy(publisherOf(keyVersions)),
            )
            .build()

    val changesParameter =
        ParameterSpec.builder(
                "changes",
                requestSupplierOf(
                    if (isContainer)
                        versionedClassName.parameterizedBy(
                            containerEventRowEventClassName.parameterizedBy(valueTypeName),
                        )
                    else versioned,
                ),
            )
            .build()

    val fetchParameter =
        ParameterSpec.builder(
                "fetch",
                when {
                    isSuspending ->
                        LambdaTypeName.get(
                                receiver = requestClassName,
                                parameters =
                                    if (isContainer)
                                        listOf(ParameterSpec.builder("key", STRING).build())
                                    else emptyList(),
                                returnType = versioned.copy(nullable = true),
                            )
                            .copy(suspending = true)
                    isContainer -> rowRequestSupplierClassName.parameterizedBy(publisherOf(versioned))
                    else -> requestSupplierOf(versioned)
                },
            )
            .build()

    val sourceClassName: ClassName =
        if (isContainer) fetchedContainerClassName else fetchedClassName
    val key = if (isContainer) "key" else ""

    val source =
        CodeBlock.builder()
            .add("%T(\n⇥", sourceClassName)
            .apply {
                if (isContainer)
                    if (isSuspending) add("keys = { query -> %N(request, query) },\n", keysParameter)
                    else
                        add(
                            "keys = { query -> %N.asFlow<%T>(with(%N) { request.invoke(query) }).%M() },\n",
                            adapterProperty,
                            keyVersions,
                            keysParameter,
                            flowFirst,
                        )
            }
            .apply {
                val arrow = if (isContainer) "key -> " else ""
                if (isSuspending)
                    add(
                        "fetch = { $arrow%N(request${if (isContainer) ", key" else ""}) },\n",
                        fetchParameter,
                    )
                else
                    add(
                        "fetch = { $arrow%N.asFlow<%T>(with(%N) { request.invoke($key) }).%M() },\n",
                        adapterProperty,
                        versioned,
                        fetchParameter,
                        flowFirstOrNull,
                    )
            }
            .add(
                "changes = { %N.asFlow(with(%N) { request.invoke() }) },\n",
                adapterProperty,
                changesParameter,
            )
            .add("⇤)")
            .build()

    val sourceParameters =
        listOfNotNull(keysParameter.takeIf { isContainer }, fetchParameter, changesParameter)

    fun FunSpec.Builder.addKdocOfSource() = apply {
        addKdoc(
            if (isContainer)
                """
                Binds a Container whose Rows are fetched again for each late peer. The binding keeps
                the key and the version of each Row in memory, and discards the values. Use it for
                data that the source can read again, such as the data of a database.
                """
                    .trimIndent()
            else
                """
                Binds Subjects that are fetched again for each late peer. The binding keeps the
                version of each requested Subject in memory, and discards the value. Use it for data
                that the source can read again, such as the data of a database.
                """
                    .trimIndent(),
        )
        addKdoc("\n\n@param %N configures the binding.", configureParameter)
        if (isContainer)
            addKdoc("\n@param %N reads the keys that the query needs, with their versions.", keysParameter)
        addKdoc(
            if (isSuspending)
                "\n@param %N reads the current value, or returns `null` when it does not exist."
            else "\n@param %N reads the current value. An empty publisher means that it does not exist.",
            fetchParameter,
        )
        addKdoc(
            "\n@param %N provides the changes. Each change holds the full value and its version.",
            changesParameter,
        )
        addKdoc("\n@see %T", sourceClassName)
    }

    val byNamespace =
        FunSpec.builder("namespace")
            .addKdocOfSource()
            .addAnnotation(JvmOverloads::class)
            .addParameter(antNamespaceParameter)
            .addParameter(configureParameter)
            .addParameters(sourceParameters)
            .addCode("%N.%N(%N, %N) { request ->\n⇥", binderProperty, bindFunction, configureParameter, antNamespaceParameter)
            .addCode(source)
            .addCode("⇤\n}")
            .build()

    val byPattern =
        FunSpec.builder("pattern")
            .addKdocOfSource()
            .addAnnotation(JvmOverloads::class)
            .addParameter(patternParameter)
            .addParameter(configureParameter)
            .addParameters(sourceParameters)
            .addCode(
                "%N(%T(%N), %N, ${sourceParameters.joinToString { it.name }})",
                byNamespace,
                antPatternNamespaceClassName,
                patternParameter,
                configureParameter,
            )
            .build()

    if (!isSuspending) return listOf(byNamespace, byPattern)

    val sourceParameter =
        ParameterSpec.builder(
                "source",
                LambdaTypeName.get(
                        receiver = requestClassName,
                        returnType = sourceClassName.parameterizedBy(valueTypeName),
                    )
                    .copy(suspending = true),
            )
            .build()

    fun FunSpec.Builder.addKdocOfRequestSource() = apply {
        addKdoc(
            """
            Binds a source that is created for each requested Subject. Late peers of the Subject
            share the source.

            @param %N configures the binding.
            @param %N creates the source for the request. When it throws, the binding publishes Unavailable.
            @see %T
            """
                .trimIndent(),
            configureParameter,
            sourceParameter,
            sourceClassName,
        )
    }

    val bySourceNamespace =
        FunSpec.builder("namespace")
            .addKdocOfRequestSource()
            .addParameter(antNamespaceParameter)
            .addParameter(configureParameter)
            .addParameter(sourceParameter)
            .addCode(
                "%N.%N(%N, %N, %N)",
                binderProperty,
                bindFunction,
                configureParameter,
                antNamespaceParameter,
                sourceParameter,
            )
            .build()

    val bySourcePattern =
        FunSpec.builder("pattern")
            .addKdocOfRequestSource()
            .addParameter(patternParameter)
            .addParameter(configureParameter)
            .addParameter(sourceParameter)
            .addCode(
                "%N(%T(%N), %N, %N)",
                bySourceNamespace,
                antPatternNamespaceClassName,
                patternParameter,
                configureParameter,
                sourceParameter,
            )
            .build()

    return listOf(byNamespace, byPattern, bySourceNamespace, bySourcePattern)
}

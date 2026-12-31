import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier.INLINE
import com.squareup.kotlinpoet.KModifier.NOINLINE
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.asClassName

object Channel : FunctionProvider {

    override fun invoke(
        binderProperty: PropertySpec,
        adapterProperty: PropertySpec,
        configClassName: ClassName,
        parameterClassName: ClassName,
        parameterTypeName: TypeName,
        publisherType: PublisherType,
    ): Functions {

        val r = TypeVariableName("R", ANY)

        val receiveType =
            ParameterSpec("receiveType", Class::class.asClassName().parameterizedBy(r))

        val bindFunction = MemberName(binderClassName, "bindChannel${configClassName.simpleName}")

        val configureParameter =
            ParameterSpec.builder(
                    "configure",
                    configBlockClassName.parameterizedBy(configClassName),
                )
                .defaultValue("ConfigBlock {}")
                .build()

        val projectedParameterTypeName =
            if (publisherType.requiresProjection) WildcardTypeName.producerOf(parameterTypeName)
            else parameterTypeName

        val channelRequestReceiveType =
            channelRequestClassName.parameterizedBy(
                publisherType.className.parameterizedBy(
                    if (parameterTypeName == ANY) r else parameterTypeName,
                ),
            )

        val receivedPublisher =
            publisherType.className.parameterizedBy(
                if (parameterTypeName == ANY) r else parameterTypeName,
            )
        val sentPublisher = publisherType.className.parameterizedBy(projectedParameterTypeName)

        val channelSupplierParameter =
            ParameterSpec.builder(
                    "supplier",
                    if (publisherType.isSuspending)
                        LambdaTypeName.get(
                                parameters =
                                    listOf(
                                        ParameterSpec.builder("receive", receivedPublisher).build(),
                                    ),
                                returnType = sentPublisher,
                            )
                            .copy(suspending = true)
                    else channelSupplierClassName.parameterizedBy(receivedPublisher, sentPublisher),
                )
                .build()

        val channelRequestSupplierParameter =
            ParameterSpec.builder(
                    "supplier",
                    if (publisherType.isSuspending)
                        LambdaTypeName.get(
                                receiver = channelRequestReceiveType,
                                returnType = sentPublisher,
                            )
                            .copy(suspending = true)
                    else
                        channelRequestSupplierClassName.parameterizedBy(
                            receivedPublisher,
                            sentPublisher,
                        ),
                )
                .build()

        /** An inline function can pass on a parameter of a function type only when it is noinline. */
        fun ParameterSpec.forInline() =
            if (publisherType.isSuspending) toBuilder().addModifiers(NOINLINE).build() else this

        val byNamespaceFunction =
            FunSpec.builder("namespace")
                .addParameter(antNamespaceParameter)
                .apply {
                    if (parameterTypeName == ANY) {
                        addTypeVariable(r)
                        addParameter(receiveType)
                    }
                }
                .addParameter(configureParameter)
                .addParameter(channelRequestSupplierParameter)
                .addCode(
                    "%N.%N(%N, %N,%L) { request -> ",
                    binderProperty,
                    bindFunction,
                    configureParameter,
                    antNamespaceParameter,
                    if (parameterTypeName == ANY) CodeBlock.of(" %N,", receiveType)
                    else CodeBlock.of(""),
                )
                .addCode(
                    if (publisherType.isSuspending)
                        CodeBlock.of("%N(request)", channelRequestSupplierParameter)
                    else
                        CodeBlock.of(
                            "%N.asFlow(with(%N) { %T(request.pathParameters, request.pathVariables, request.queryParameters, %N.asPublisher(request.receive), request.requestedPath).invoke() })",
                            adapterProperty,
                            channelRequestSupplierParameter,
                            channelRequestReceiveType,
                            adapterProperty,
                        ),
                )
                .addCode(" }")
                .build()

        val byNamespaceReifiedFunction =
            if (parameterTypeName == ANY)
                FunSpec.builder("namespace")
                    .addParameter(antNamespaceParameter)
                    .apply {
                        if (parameterTypeName == ANY) {
                            addModifiers(INLINE)
                            addTypeVariable(r.copy(reified = true))
                        }
                    }
                    .addParameter(configureParameter)
                    .addParameter(channelRequestSupplierParameter.forInline())
                    .addCode(
                        """
                        %N(%N, %T::class.java, %N, %N)
                        """
                            .trimIndent(),
                        byNamespaceFunction,
                        antNamespaceParameter,
                        r,
                        configureParameter,
                        channelRequestSupplierParameter,
                    )
                    .build()
            else null

        val byPatternFunction =
            FunSpec.builder("pattern")
                .addParameter(patternParameter)
                .apply {
                    if (parameterTypeName == ANY) {
                        addTypeVariable(r)
                        addParameter(receiveType)
                    }
                }
                .addParameter(configureParameter)
                .addParameter(channelRequestSupplierParameter)
                .addCode(
                    """
                    val namespace = %T(%N)
                    %N(namespace,%L %N, %N)
                    """
                        .trimIndent(),
                    antPatternNamespaceClassName,
                    patternParameter,
                    byNamespaceFunction,
                    if (parameterTypeName == ANY) CodeBlock.of(" %N,", receiveType)
                    else CodeBlock.of(""),
                    configureParameter,
                    channelRequestSupplierParameter,
                )
                .build()

        val byPatternReifiedFunction =
            if (parameterTypeName == ANY)
                FunSpec.builder("pattern")
                    .addParameter(patternParameter)
                    .apply {
                        if (parameterTypeName == ANY) {
                            addModifiers(INLINE)
                            addTypeVariable(r.copy(reified = true))
                        }
                    }
                    .addParameter(configureParameter)
                    .addParameter(channelRequestSupplierParameter.forInline())
                    .addCode(
                        """
                        %N(%N, %T::class.java, %N, %N)
                        """
                            .trimIndent(),
                        byPatternFunction,
                        patternParameter,
                        r,
                        configureParameter,
                        channelRequestSupplierParameter,
                    )
                    .build()
            else null

        val byPathFunction =
            FunSpec.builder("path")
                .addParameter(pathParameter)
                .apply {
                    if (parameterTypeName == ANY) {
                        addTypeVariable(r)
                        addParameter(receiveType)
                    }
                }
                .addParameter(configureParameter)
                .addParameter(channelSupplierParameter)
                .addCode(
                    """
                    val namespace = %T(%N)
                    check(namespace.isExact) { %S }
                    %N(namespace,%L %N) { %N(receive) }
                    """
                        .trimIndent(),
                    antPatternNamespaceClassName,
                    pathParameter,
                    "Requires exact path without wildcards or path variables, consider using ${byPatternFunction.name}",
                    byNamespaceFunction,
                    if (parameterTypeName == ANY) CodeBlock.of(" %N,", receiveType)
                    else CodeBlock.of(""),
                    configureParameter,
                    channelSupplierParameter,
                )
                .build()

        val byPathReifiedFunction =
            if (parameterTypeName == ANY)
                FunSpec.builder("path")
                    .addParameter(pathParameter)
                    .apply {
                        if (parameterTypeName == ANY) {
                            addModifiers(INLINE)
                            addTypeVariable(r.copy(reified = true))
                        }
                    }
                    .addParameter(configureParameter)
                    .addParameter(channelSupplierParameter.forInline())
                    .addCode(
                        """
                        %N(%N, %T::class.java, %N, %N)
                        """
                            .trimIndent(),
                        byPathFunction,
                        pathParameter,
                        r,
                        configureParameter,
                        channelSupplierParameter,
                    )
                    .build()
            else null

        return Functions(
            listOfNotNull(
                byNamespaceFunction,
                byNamespaceReifiedFunction,
                byPatternFunction,
                byPatternReifiedFunction,
                byPathFunction,
                byPathReifiedFunction,
            ),
        )
    }
}

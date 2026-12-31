import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName

data class Functions(val publisherFunctions: List<FunSpec>)

fun interface FunctionProvider {
    operator fun invoke(
        binderProperty: PropertySpec,
        adapterProperty: PropertySpec,
        configClassName: ClassName,
        parameterClassName: ClassName,
        parameterTypeName: TypeName,
        publisherType: PublisherType,
    ): Functions
}

/**
 * The type of a function that supplies a publisher of [element] for a request. The Kotlin API uses a
 * suspending function. The other APIs share a functional interface that Java can implement.
 */
internal fun PublisherType.requestSupplierOf(element: TypeName): TypeName {
    val publisher = className.parameterizedBy(element)
    return if (isSuspending)
        LambdaTypeName.get(receiver = requestClassName, returnType = publisher)
            .copy(suspending = true)
    else requestSupplierClassName.parameterizedBy(publisher)
}

/** Calls [bindFunction] with a supplier that has the type of [requestSupplierOf]. */
internal fun PublisherType.bindRequestSupplier(
    binderProperty: PropertySpec,
    bindFunction: MemberName,
    configureParameter: ParameterSpec,
    adapterProperty: PropertySpec,
    supplierParameter: ParameterSpec,
): CodeBlock =
    if (isSuspending)
        CodeBlock.of(
            "%N.%N(%N, %N, %N)",
            binderProperty,
            bindFunction,
            configureParameter,
            antNamespaceParameter,
            supplierParameter,
        )
    else
        CodeBlock.of(
            "%N.%N(%N, %N) { request -> %N.asFlow(with(%N) { request.invoke() }) }",
            binderProperty,
            bindFunction,
            configureParameter,
            antNamespaceParameter,
            adapterProperty,
            supplierParameter,
        )

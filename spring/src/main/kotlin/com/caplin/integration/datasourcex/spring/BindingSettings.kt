package com.caplin.integration.datasourcex.spring

import com.caplin.integration.datasourcex.reactive.api.ConfigBlock
import com.caplin.integration.datasourcex.reactive.api.SubjectConfig

/**
 * Settings for the handler method of one pattern, as a bean. Use it for a setting that the
 * annotations do not have, such as the refinement of a container.
 *
 * The method decides which configuration applies:
 *
 * | The method returns                        | Configuration            |
 * |-------------------------------------------|--------------------------|
 * | A stream of `ContainerEvent`              | `ActiveContainerConfig`  |
 * | A `FetchedContainer`                      | `FetchedContainerConfig` |
 * | A `Fetched`                               | `FetchedConfig`          |
 * | A stream of values                        | `ActiveConfig`           |
 * | A stream for a client that sends messages | `ChannelConfig`          |
 *
 * The record type and the object mappings of the annotations replace those of the [configure]
 * block. The application does not start when no method has the [pattern], or when [type] is not the
 * configuration of the method.
 *
 * @property pattern the pattern of the `DataMessageMapping` annotation.
 * @property type the configuration that the block changes, or one of its supertypes.
 */
class BindingSettings<C : SubjectConfig>(
    val pattern: String,
    val type: Class<C>,
    private val configure: ConfigBlock<C>,
) {
    internal fun applyTo(config: SubjectConfig) {
        check(type.isInstance(config)) {
            "The settings of $pattern are for ${type.name}, and its method uses ${config.javaClass.name}"
        }
        with(configure) { type.cast(config).invoke() }
    }

    companion object {
        /** Creates the settings of [pattern] for the configuration [C]. */
        inline operator fun <reified C : SubjectConfig> invoke(
            pattern: String,
            configure: ConfigBlock<C>,
        ): BindingSettings<C> = BindingSettings(pattern, C::class.java, configure)
    }
}

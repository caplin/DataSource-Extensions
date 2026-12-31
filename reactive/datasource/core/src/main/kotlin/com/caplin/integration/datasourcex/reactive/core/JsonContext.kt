package com.caplin.integration.datasourcex.reactive.core

import com.caplin.datasource.DataSource
import com.caplin.datasource.messaging.CachedMessageFactory
import com.caplin.datasource.messaging.MessageFactory
import com.caplin.datasource.messaging.json.JsonChannelMessage
import com.caplin.datasource.messaging.json.JsonHandler
import com.caplin.datasource.messaging.json.JsonMessage
import com.caplin.integration.datasourcex.reactive.api.JsonText
import com.caplin.integration.datasourcex.reactive.api.JsonTree
import com.caplin.integration.datasourcex.util.PathAndQuery
import java.util.concurrent.ConcurrentHashMap

internal class JsonContext(private val dataSource: DataSource) {

    private companion object {
        private val treeRoots = ConcurrentHashMap<JsonHandler<*>, Class<*>>()

        /**
         * The base class of every tree [handler] makes, e.g. Jackson 3's for a Jackson 3 handler.
         */
        private fun treeRoot(handler: JsonHandler<Any?>): Class<*> =
            treeRoots.computeIfAbsent(handler) {
                generateSequence(checkNotNull(handler.parse("{}")).javaClass) { it.superclass }
                    .last { it != Any::class.java }
            }
    }

    // Read on every use: the DataSource's handler can be replaced after binding.
    @Suppress("UNCHECKED_CAST")
    private val jsonHandler: JsonHandler<Any?>
        get() = dataSource.extraConfiguration.jsonHandler as JsonHandler<Any?>

    fun CachedMessageFactory.createMessage(path: PathAndQuery, value: Any): JsonMessage =
        createJsonMessage(path.value, toJsonValue(value))

    /**
     * An image of [value]. `createJsonMessage` works only with a caching publisher, which keeps
     * each value. The other publishers have only this deprecated function.
     */
    @Suppress("DEPRECATION")
    fun MessageFactory.createImage(path: PathAndQuery, value: Any): JsonMessage =
        jsonHandler.let { handler ->
            createJsonImageMessage(
                path.value,
                handler.format(handler.toJsonTree(toJsonValue(value))),
            )
        }

    /**
     * [value] as the DataSource sends it: [JsonText] and foreign [JsonTree]s as the handler's tree.
     */
    fun toJsonValue(value: Any): Any =
        when (value) {
            is JsonText -> checkNotNull(jsonHandler.parse(value.json))
            is JsonTree ->
                jsonHandler.let { handler ->
                    if (treeRoot(handler).isInstance(value.tree)) value.tree
                    else checkNotNull(handler.parse(value.tree.toString()))
                }
            else -> value
        }

    /**
     * Reads the fields of [value] from its JSON tree. The tree is read for the first field only,
     * because this takes much longer than a filter or a sort. Use one reader for each value.
     */
    fun readerOf(value: Any): FieldReader {
        val root by
            lazy(LazyThreadSafetyMode.PUBLICATION) {
                jsonHandler.let { it.toObject(it.toJsonTree(toJsonValue(value)), Any::class.java) }
            }
        return FieldReader { field ->
            field.path?.read(root) ?: (root as? Map<*, *>)?.get(field.name)
        }
    }

    fun <R : Any> JsonChannelMessage.decode(receiveType: Class<R>): R =
        when (receiveType) {
            JsonText::class.java -> receiveType.cast(JsonText(jsonHandler.format(jsonObject)))
            JsonTree::class.java -> receiveType.cast(JsonTree(checkNotNull(jsonObject)))
            else -> getJsonAsType(receiveType)
        }
}

package com.caplin.integration.datasourcex.util.serialization.fory

import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.toPersistentSet
import org.apache.fory.context.CopyContext
import org.apache.fory.context.ReadContext
import org.apache.fory.resolver.TypeResolver
import org.apache.fory.serializer.collection.CollectionSerializer

/** A Fory [CollectionSerializer] for [PersistentSet] (Ordered implementation). */
internal class PersistentOrderedSetSerializer(
    typeResolver: TypeResolver,
    type: Class<PersistentSet<*>>,
) : CollectionSerializer<PersistentSet<*>>(typeResolver, type, true) {

    override fun newCollection(
        readContext: ReadContext,
        elementReadAlwaysAdvances: Boolean,
    ): MutableCollection<*> {
        val numElements =
            readCollectionSize(readContext, readContext.buffer, elementReadAlwaysAdvances)
        setNumElements(numElements)
        val set = LinkedHashSet<Any?>(numElements)
        readContext.reference(set)
        return set
    }

    override fun newCollection(
        copyContext: CopyContext,
        collection: Collection<*>,
    ): MutableCollection<*> {
        return LinkedHashSet<Any?>(collection.size)
    }

    @Suppress("UNCHECKED_CAST")
    override fun onCollectionRead(collection: Collection<*>): PersistentSet<*> {
        return (collection as Collection<Any>).toPersistentSet()
    }
}

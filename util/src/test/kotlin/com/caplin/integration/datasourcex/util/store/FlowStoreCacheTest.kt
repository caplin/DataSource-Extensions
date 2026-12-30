package com.caplin.integration.datasourcex.util.store

import com.caplin.integration.datasourcex.util.flow.VersionedMapEvent
import com.github.benmanes.caffeine.cache.Caffeine
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.util.concurrent.atomic.AtomicInteger

class FlowStoreCacheTest :
    FunSpec({
        fun newCache() = FlowStoreCache<String, String>(Caffeine.newBuilder().build())

        test("getOrLoad caches the loaded value and serves it cache-first") {
            val calls = AtomicInteger(0)
            val cache = newCache()
            val load = { k: String ->
                calls.incrementAndGet()
                Versioned("v:$k", 1L)
            }

            cache.getOrLoad("k", load) shouldBe Live("v:k", Version(1))
            cache.getOrLoad("k", load) shouldBe Live("v:k", Version(1))
            calls.get() shouldBe 1
        }

        test("a load that finds nothing caches nothing") {
            val cache = newCache()

            cache.getOrLoad("missing") { null }.shouldBeNull()
            cache.getIfPresent("missing").shouldBeNull()
        }

        test("putIfNewer keeps the strictly-newer resident entry") {
            val cache = newCache()

            cache.putIfNewer("k", Live("v5", Version(5))) shouldBe Live("v5", Version(5))
            cache.putIfNewer("k", Live("v3", Version(3))) shouldBe
                Live("v5", Version(5)) // older rejected
            cache.putIfNewer("k", Live("v5b", Version(5))) shouldBe
                Live("v5", Version(5)) // equal rejected
            cache.putIfNewer("k", Live("v9", Version(9))) shouldBe Live("v9", Version(9))
        }

        test("reflectIfNewer seeds an absent key and updates a resident entry, version-gated") {
            val cache = newCache()

            cache.reflectIfNewer(VersionedMapEvent.Upsert("k", "v1", 1L)) // absent -> seeded
            cache.getIfPresent("k") shouldBe Live("v1", Version(1))

            cache.reflectIfNewer(VersionedMapEvent.Upsert("k", "v3", 3L)) // newer -> applied
            cache.getIfPresent("k") shouldBe Live("v3", Version(3))
            cache.reflectIfNewer(VersionedMapEvent.Upsert("k", "stale", 2L)) // older -> ignored
            cache.getIfPresent("k") shouldBe Live("v3", Version(3))
            cache.reflectIfNewer(VersionedMapEvent.Removed("k", 6L)) // newer -> tombstone
            cache.getIfPresent("k") shouldBe Tombstone(Version(6))
        }

        test("rejects a LoadingCache, whose own loader would bypass version gating") {
            val loading =
                Caffeine.newBuilder().build<String, CacheEntry<String>?> { Live("v", Version(1)) }

            shouldThrow<IllegalArgumentException> { FlowStoreCache(loading) }
        }
    })

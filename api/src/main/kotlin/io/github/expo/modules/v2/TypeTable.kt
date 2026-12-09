package io.github.expo.modules.v2

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The classes of one kind [ExpoTypes] has resolved, each to one [T] for the life of the process, and
 * numbered from 1 in the order they were first needed. The number is the id native code keys the
 * class by; 0 is never one.
 */
internal class TypeTable<T : Any> {
  private val byClass = ConcurrentHashMap<Class<*>, T>()

  /** Append-only, so entry `id` sits at `id - 1`. A slot is null while its entry is being made. */
  private val byId = CopyOnWriteArrayList<T?>()

  operator fun get(clazz: Class<*>): T? = byClass[clazz]

  operator fun get(id: Int): T? = byId.getOrNull(id - 1)

  /**
   * The entry of [clazz], made now by [create] with the next id if it has none. The id is taken
   * before [create] runs, so making the entry may resolve other classes of this kind - they take the
   * ids after it - but not [clazz] itself.
   */
  fun getOrAdd(clazz: Class<*>, create: (id: Int) -> T): T =
    this[clazz] ?: synchronized(this) {
      this[clazz] ?: run {
        byId += null
        val id = byId.size
        create(id).also { entry ->
          byId[id - 1] = entry
          byClass[clazz] = entry
        }
      }
    }
}

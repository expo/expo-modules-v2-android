package io.github.expo.modules.v2.testapp

import io.github.expo.kolibri.CalledFromNative
import io.github.expo.modules.v2.testsupport.ExpoHermes
import io.github.expo.modules.v2.testsupport.HermesRuntime
import io.github.expo.modules.v2.types.AnyType
import io.github.expo.modules.v2.types.CommonDescriptors
import io.github.expo.modules.v2.types.TypeDescriptor
import io.github.expo.modules.v2.types.buffered
import io.github.expo.modules.v2.views.MountedViewProps
import io.github.expo.modules.v2.views.PropsMask
import io.github.expo.modules.v2.views.ViewPropSpec
import io.github.expo.modules.v2.views.ViewPropsDecoder
import io.github.expo.modules.v2.views.ViewPropsNatives
import io.github.expo.modules.v2.views.ViewPropsStage
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** What a gradient view declares: `colors: IntArray?`, `locations: FloatArray?`, and the other primitive arrays. */
private class ArrayProps(
  val title: String = "",
  val width: Double = 1.0,
  val colors: IntArray? = null,
  val locations: FloatArray? = null,
  val longs: LongArray = LongArray(0),
  val doubles: DoubleArray = DoubleArray(0),
  val flags: BooleanArray = BooleanArray(0),
  val anything: Any? = null,
) {
  /** Arrays compare by identity; this compares what is in them. */
  fun snapshot(): List<Any?> = listOf(
    title,
    width,
    colors?.toList(),
    locations?.toList(),
    longs.toList(),
    doubles.toList(),
    flags.toList(),
    anything,
  )
}

private val ARRAY_DEFAULTS = ArrayProps()

private object ArrayPropsDecoder : ViewPropsDecoder<ArrayProps>(
  listOf(
    ViewPropSpec("title", AnyType(CommonDescriptors.STRING).buffered()),
    ViewPropSpec("width", AnyType(CommonDescriptors.DOUBLE_BOXED)),
    ViewPropSpec("colors", AnyType(TypeDescriptor.IntArray(true))),
    ViewPropSpec("locations", AnyType(TypeDescriptor.FloatArray(true))),
    ViewPropSpec("longs", AnyType(TypeDescriptor.LongArray(false))),
    ViewPropSpec("doubles", AnyType(TypeDescriptor.DoubleArray(false))),
    ViewPropSpec("flags", AnyType(TypeDescriptor.BooleanArray(false))),
    ViewPropSpec("anything", AnyType(CommonDescriptors.ANY_NULL)),
  ),
) {
  override fun defaults() = ARRAY_DEFAULTS

  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
  private fun decode(baseHandle: Long, payloadLength: Int, releasedCount: Int, mode: Int): Long =
    stage(baseHandle, payloadLength, releasedCount, mode) { props, input ->
      val d = ARRAY_DEFAULTS
      ArrayProps(
        title = input.bufferedString(0, props.title, d.title),
        width = input.double(1, props.width, d.width),
        colors = input.slot(2, props.colors, d.colors, TypeDescriptor.IntArray(true)),
        locations = input.slot(3, props.locations, d.locations, TypeDescriptor.FloatArray(true)),
        longs = input.slot(4, props.longs, d.longs, TypeDescriptor.LongArray(false)),
        doubles = input.slot(5, props.doubles, d.doubles, TypeDescriptor.DoubleArray(false)),
        flags = input.slot(6, props.flags, d.flags, TypeDescriptor.BooleanArray(false)),
        anything = input.slot(7, props.anything, d.anything, CommonDescriptors.ANY_NULL),
      )
    }

  override fun changedMask(old: ArrayProps, new: ArrayProps, out: PropsMask) {
    if (old.title != new.title) out.set(0)
    if (old.width != new.width) out.set(1)
    if (old.colors !== new.colors) out.set(2)
    if (old.locations !== new.locations) out.set(3)
    if (old.longs !== new.longs) out.set(4)
    if (old.doubles !== new.doubles) out.set(5)
    if (old.flags !== new.flags) out.set(6)
    if (old.anything != new.anything) out.set(7)
  }
}

/**
 * The compiler plugin never buffers a primitive array, nor `Any`: they cross as JNI objects. Reanimated
 * animates such props (a gradient's `locations`) with `folly::dynamic` on the UI thread, so they are
 * staged from plain data with no JS runtime, and must come out as the JS path makes them.
 */
class ViewPropsTreeArrayTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  private val runtime = HermesRuntime()
  private val codec = ViewPropsNatives.createCodec(ArrayPropsDecoder)
  private val handles = mutableListOf<Long>()

  @AfterTest
  fun tearDown() {
    handles.forEach(ViewPropsStage::release)
    ViewPropsNatives.destroyCodec(codec)
    runtime.close()
  }

  private fun commit(source: String, previous: Long = 0): Long =
    ViewPropsNatives.stageTreeForTesting(codec, runtime.evaluate("($source)"), previous).also {
      if (it != 0L) handles += it
    }

  private fun commitJsi(source: String, previous: Long = 0): Long =
    ViewPropsNatives.stageForTesting(codec, runtime.evaluate("($source)"), previous).also {
      if (it != 0L) handles += it
    }

  /** Stages props as React Native's Java layer holds them (`ReadableMap.toHashMap()`), as the Animated driver sends them. */
  private fun commitJava(vararg props: Pair<String, Any?>, previous: Long = 0): Long =
    ViewPropsNatives.stageValues(
      codec,
      Array<Any?>(props.size) { props[it].first },
      Array<Any?>(props.size) { props[it].second },
      previous,
    ).also {
      if (it != 0L) handles += it
    }

  private fun mount(handle: Long, mounted: MountedViewProps<ArrayProps>? = null) =
    ArrayPropsDecoder.mount(handle, mounted)

  private fun assertSameAsJsi(source: String): ArrayProps {
    val fromTree = mount(commit(source))!!.newProps
    assertEquals(mount(commitJsi(source))!!.newProps.snapshot(), fromTree.snapshot())
    return fromTree
  }

  @Test
  fun `every primitive array stages without a runtime`() {
    val props = assertSameAsJsi(
      "{ colors: [-65536, 255], locations: [0, 0.5, 1], longs: [1, 2, 3], doubles: [0.25, -1], flags: [true, false] }",
    )

    assertEquals(listOf(-65536, 255), props.colors!!.toList())
    assertEquals(listOf(0f, 0.5f, 1f), props.locations!!.toList())
    assertEquals(listOf(1L, 2L, 3L), props.longs.toList())
    assertEquals(listOf(0.25, -1.0), props.doubles.toList())
    assertEquals(listOf(true, false), props.flags.toList())
  }

  @Test
  fun `an animated locations update keeps the other props and shares them`() {
    val first = commit("{ title: 'Gradient', colors: [1, 2], locations: [0, 1] }")
    val mounted = mount(first)!!.new

    val diff = mount(commit("{ locations: [0.25, 0.75] }", first), mounted)!!

    assertEquals(listOf("locations"), diff.changedNames)
    assertEquals(listOf(0.25f, 0.75f), diff.newProps.locations!!.toList())
    assertSame(mounted.props.colors, diff.newProps.colors)
    assertEquals("Gradient", diff.newProps.title)
  }

  @Test
  fun `empty arrays and null resets`() {
    val first = commit("{ colors: [1], locations: [], longs: [4] }")
    val mounted = mount(first)!!.new
    assertEquals(0, mounted.props.locations!!.size)

    val diff = mount(commit("{ colors: null, longs: null }", first), mounted)!!

    assertNull(diff.newProps.colors)
    assertEquals(0, diff.newProps.longs.size)
    assertEquals(listOf("colors", "longs"), diff.changedNames)
  }

  @Test
  fun `an array with a wrong element fails alone`() {
    val first = commit("{ title: 'A' }")
    val mounted = mount(first)!!.new

    val diff = mount(commit("{ locations: [0, 'x'], flags: [1], width: 7 }", first), mounted)!!

    assertEquals(listOf("width"), diff.changedNames)
    assertNull(diff.newProps.locations)
  }

  @Test
  fun `arrays cross together with buffered and raw props`() {
    val props = assertSameAsJsi("{ title: 'Ünï', width: 3, colors: [7], locations: [0.5] }")

    assertEquals("Ünï", props.title)
    assertEquals(3.0, props.width)
  }

  @Test
  fun `Any crosses as the JS path makes it`() {
    val props = assertSameAsJsi("{ anything: { a: [1, 'two', true, null], b: { c: 'ž😀' }, d: 2.5 } }")

    assertEquals(
      mapOf("a" to listOf(1.0, "two", true, null), "b" to mapOf("c" to "ž😀"), "d" to 2.5),
      props.anything,
    )
  }

  @Test
  fun `a prop that keeps failing is logged once for the view type`() {
    var handle = commit("{ title: 'A' }")
    // A frame of an animation commits the same bad value again and again.
    repeat(20) { commit("{ colors: ['x'] }", handle).also { if (it != 0L) handle = it } }

    assertEquals("A", mount(handle)!!.newProps.title)
  }

  @Test
  fun `Java values stage as the JS path makes them`() {
    val fromJava = mount(
      commitJava(
        "title" to "Ünï ž😀",
        "width" to 3.0,
        "colors" to arrayListOf(-65536.0, 255.0),
        "locations" to arrayListOf(0.0, 0.5, 1.0),
        "longs" to arrayListOf(1.0, 2.0),
        "doubles" to arrayListOf(0.25, -1.0),
        "flags" to arrayListOf(true, false),
        "anything" to hashMapOf("a" to arrayListOf(1.0, "two", true, null), "b" to hashMapOf("c" to "ž😀")),
      ),
    )!!.newProps
    val fromJs = mount(
      commitJsi(
        "{ title: 'Ünï ž😀', width: 3, colors: [-65536, 255], locations: [0, 0.5, 1], longs: [1, 2], " +
          "doubles: [0.25, -1], flags: [true, false], anything: { a: [1, 'two', true, null], b: { c: 'ž😀' } } }",
      ),
    )!!.newProps

    assertEquals(fromJs.snapshot(), fromJava.snapshot())
  }

  @Test
  fun `an animated Java value keeps the other props, and null resets`() {
    val first = commit("{ title: 'Gradient', colors: [1, 2], locations: [0, 1] }")
    val mounted = mount(first)!!.new

    val diff = mount(commitJava("locations" to arrayListOf(0.25, 0.75), "colors" to null, previous = first), mounted)!!

    assertEquals(listOf("colors", "locations"), diff.changedNames)
    assertEquals(listOf(0.25f, 0.75f), diff.newProps.locations!!.toList())
    assertNull(diff.newProps.colors)
    assertEquals("Gradient", diff.newProps.title)
  }

  @Test
  fun `boxed Java numbers other than Double are numbers`() {
    val props = mount(commitJava("width" to 7, "locations" to arrayListOf(1, 2L, 0.5f)))!!.newProps

    assertEquals(7.0, props.width)
    assertEquals(listOf(1f, 2f, 0.5f), props.locations!!.toList())
  }

  @Test
  fun `a Java value equal to the props it is staged on changes nothing`() {
    val first = commit("{ width: 2 }")

    assertEquals(0L, commitJava("width" to 2.0, previous = first))
  }
}

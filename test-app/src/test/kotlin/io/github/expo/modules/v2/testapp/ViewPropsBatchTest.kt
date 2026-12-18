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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

private data class BadgeProps(
  val label: String = "",
  val size: Double = 1.0,
  val points: List<Double> = emptyList(),
  val note: String = "",
)

private val badgeSpecs = listOf(
  ViewPropSpec("label", AnyType(CommonDescriptors.STRING).buffered()),
  ViewPropSpec("size", AnyType(CommonDescriptors.DOUBLE_BOXED)),
  ViewPropSpec(
    "points",
    AnyType(TypeDescriptor.Parametrized(List::class.java, false, arrayOf(CommonDescriptors.DOUBLE_BOXED))).buffered(),
  ),
  // Crosses as a JNI object, which a batch can't carry.
  ViewPropSpec("note", AnyType(CommonDescriptors.STRING)),
)

/** A decoder that decodes in batches. [Unbatched] is the same one without. */
private open class BadgeDecoder : ViewPropsDecoder<BadgeProps>(badgeSpecs) {
  private val defaults = BadgeProps()

  override fun defaults() = defaults

  override val supportsBatch: Boolean get() = true

  override fun decodeBatched(baseHandle: Long, payloadLength: Int, releasedCount: Int, mode: Int): Long =
    decode(baseHandle, payloadLength, releasedCount, mode)

  @CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
  private fun decode(baseHandle: Long, payloadLength: Int, releasedCount: Int, mode: Int): Long =
    stage(baseHandle, payloadLength, releasedCount, mode) { props, input ->
      BadgeProps(
        label = input.buffered(LABEL, props.label, defaults.label),
        size = input.double(SIZE, props.size, defaults.size),
        points = input.buffered(POINTS, props.points, defaults.points),
        note = input.slot(NOTE, props.note, defaults.note),
      )
    }

  override fun changedMask(old: BadgeProps, new: BadgeProps, out: PropsMask) {
    if (old.label != new.label) out.set(LABEL)
    if (old.size != new.size) out.set(SIZE)
    if (old.points !== new.points) out.set(POINTS)
    if (old.note != new.note) out.set(NOTE)
  }

  companion object {
    const val LABEL = 0
    const val SIZE = 1
    const val POINTS = 2
    const val NOTE = 3
  }
}

private object Batched : BadgeDecoder()

private object Unbatched : BadgeDecoder() {
  override val supportsBatch: Boolean get() = false
}

/**
 * Props staged in the committing thread's batch (`ViewPropsBatch`), decoded in one call at the
 * flush that a commit hook runs before the commit mounts.
 */
class ViewPropsBatchTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  private val runtime = HermesRuntime()
  private val batched = ViewPropsNatives.createCodec(Batched)
  private val unbatched = ViewPropsNatives.createCodec(Unbatched)
  private val handles = mutableListOf<Long>()

  @AfterTest
  fun tearDown() {
    ViewPropsNatives.flushForTesting()
    handles.forEach(ViewPropsStage::release)
    ViewPropsNatives.destroyCodec(batched)
    ViewPropsNatives.destroyCodec(unbatched)
    runtime.close()
  }

  private fun stage(source: String, base: Long = 0, codec: Long = batched): Long =
    ViewPropsNatives.stageBatchedForTesting(codec, runtime.evaluate("($source)"), base).also {
      if (it != 0L) handles += it
    }

  private fun propsOf(handle: Long) = ViewPropsStage.get(handle) as BadgeProps?

  @Test
  fun `batched props resolve to nothing until the batch is flushed`() {
    val handle = stage("{ label: 'a', size: 2 }")
    assertNotEquals(0L, handle)
    assertNull(propsOf(handle))

    ViewPropsNatives.flushForTesting()
    assertEquals(BadgeProps("a", 2.0), propsOf(handle))
  }

  @Test
  fun `a batch decodes each view on top of its base, also one staged in the same batch`() {
    val first = stage("{ label: 'a', size: 2 }")
    val second = stage("{ size: 3 }", base = first)
    val other = stage("{ label: 'other' }")
    ViewPropsNatives.flushForTesting()

    assertEquals(BadgeProps("a", 2.0), propsOf(first))
    assertEquals(BadgeProps("a", 3.0), propsOf(second))
    assertEquals(BadgeProps("other"), propsOf(other))

    // The second commit changed only `size`, which a mount on top of the first one finds as is.
    val mounted = Batched.mount(first, null)!!.new
    assertEquals(listOf("size"), Batched.mount(second, mounted)!!.changedNames)
  }

  @Test
  fun `a commit that changes no prop shares the props of its base`() {
    val first = stage("{ label: 'a' }")
    val same = stage("{ label: 'a' }", base = first)
    ViewPropsNatives.flushForTesting()

    assertSame(propsOf(first), propsOf(same))
    val mounted = Batched.mount(first, null)!!.new
    assertNull(Batched.mount(same, mounted))
  }

  @Test
  fun `a release queued while a batch is pending waits for its flush`() {
    val first = stage("{ label: 'a' }")
    ViewPropsNatives.flushForTesting()

    val second = stage("{ size: 5 }", base = first)
    // Fabric freed the props of the first commit before the batch that builds on them was decoded.
    ViewPropsNatives.releaseForTesting(first)
    handles.remove(first)
    ViewPropsNatives.flushForTesting()

    assertEquals(BadgeProps("a", 5.0), propsOf(second))
    assertNull(propsOf(first))
  }

  @Test
  fun `a decoder that does not decode in batches stages at once`() {
    val handle = stage("{ label: 'now' }", codec = unbatched)
    assertEquals(BadgeProps("now"), propsOf(handle))
  }

  @Test
  fun `a prop that crosses as a JNI object stages at once, after the pending batch`() {
    val pending = stage("{ label: 'pending' }")
    val withNote = stage("{ note: 'n', size: 4 }", base = pending)

    assertEquals(BadgeProps("pending"), propsOf(pending))
    assertEquals(BadgeProps("pending", 4.0, note = "n"), propsOf(withNote))
  }

  @Test
  fun `props too large for the bridge buffer stage at once, after the pending batch`() {
    val pending = stage("{ label: 'pending' }")
    val large = stage("{ label: 'large', points: Array.from({ length: 40000 }, (_, i) => i) }", base = pending)

    assertEquals(BadgeProps("pending"), propsOf(pending))
    val props = assertNotNull(propsOf(large))
    assertEquals("large", props.label)
    assertEquals(40000, props.points.size)
  }

  @Test
  fun `a mount that comes before the flush hears when the props are decoded`() {
    val handle = stage("{ label: 'early' }")
    val heard = mutableListOf<Pair<Long, Any>>()
    val listener = ViewPropsDecoder.DecodedListener { h, target -> heard += h to target }

    // As a view that Fabric creates ahead of the commit.
    assertNull(Batched.mount(handle, null, whenDecoded = listener, target = "view"))
    ViewPropsNatives.flushForTesting()

    assertEquals(listOf<Pair<Long, Any>>(handle to "view"), heard)
    val diff = assertNotNull(Batched.mount(handle, null as MountedViewProps<BadgeProps>?))
    assertEquals(BadgeProps("early"), diff.newProps)
  }
}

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

private data class TreeProps(
  val title: String = "Untitled",
  val width: Double = 100.0,
  val visible: Boolean = true,
  val count: Int? = null,
  val tags: List<String> = emptyList(),
  val points: List<Double> = emptyList(),
  val align: CardAlign = CardAlign.START,
  val shadow: BoxShadow = BoxShadow("none", 0.0, 0.0 to 0.0, false),
  val outline: BoxShadow? = null,
  val extras: Map<String, Int> = emptyMap(),
  val label: String? = null,
  // Crosses as a JNI object, not in the buffer: a tree cannot stage it.
  val ring: BoxShadow? = null,
)

private const val TITLE = 0
private const val WIDTH = 1
private const val VISIBLE = 2
private const val COUNT = 3
private const val TAGS = 4
private const val POINTS = 5
private const val ALIGN = 6
private const val SHADOW = 7
private const val OUTLINE = 8
private const val EXTRAS = 9
private const val LABEL = 10
private const val RING = 11

private val TREE_TAGS_TYPE = TypeDescriptor.Parametrized(List::class.java, false, arrayOf(CommonDescriptors.STRING))
private val TREE_POINTS_TYPE =
  TypeDescriptor.Parametrized(List::class.java, false, arrayOf(CommonDescriptors.DOUBLE_BOXED))
private val TREE_ALIGN_TYPE = TypeDescriptor.Simple(CardAlign::class.java, false)
private val TREE_SHADOW_TYPE = TypeDescriptor.Simple(BoxShadow::class.java, false)
private val TREE_OUTLINE_TYPE = TypeDescriptor.Simple(BoxShadow::class.java, true)
private val TREE_EXTRAS_TYPE =
  TypeDescriptor.Parametrized(Map::class.java, false, arrayOf(CommonDescriptors.STRING, CommonDescriptors.INT_BOXED))

private object TreePropsDecoder : ViewPropsDecoder<TreeProps>(
  listOf(
    ViewPropSpec("title", AnyType(CommonDescriptors.STRING).buffered()),
    ViewPropSpec("width", AnyType(CommonDescriptors.DOUBLE_BOXED)),
    ViewPropSpec("visible", AnyType(CommonDescriptors.BOOLEAN_BOXED)),
    ViewPropSpec("count", AnyType(CommonDescriptors.INT_BOXED_NULL)),
    ViewPropSpec("tags", AnyType(TREE_TAGS_TYPE).buffered()),
    ViewPropSpec("points", AnyType(TREE_POINTS_TYPE).buffered()),
    ViewPropSpec("align", AnyType(TREE_ALIGN_TYPE).buffered()),
    ViewPropSpec("shadow", AnyType(TREE_SHADOW_TYPE).buffered()),
    ViewPropSpec("outline", AnyType(TREE_OUTLINE_TYPE).buffered()),
    ViewPropSpec("extras", AnyType(TREE_EXTRAS_TYPE).buffered()),
    ViewPropSpec("label", AnyType(CommonDescriptors.STRING_NULL).buffered()),
    ViewPropSpec("ring", AnyType(TREE_OUTLINE_TYPE)),
  ),
) {
  private val defaults = TreeProps()

  override fun defaults() = defaults

  @Suppress("unused")
  @CalledFromNative(by = "expo-modules-v2/views/ViewPropsCodec.h")
  private fun decode(baseHandle: Long, payloadLength: Int, releasedCount: Int, mode: Int): Long =
    stage(baseHandle, payloadLength, releasedCount, mode) { props, input ->
      TreeProps(
        title = input.bufferedString(TITLE, props.title, defaults.title),
        width = input.double(WIDTH, props.width, defaults.width),
        visible = input.boolean(VISIBLE, props.visible, defaults.visible),
        count = input.slot(COUNT, props.count, defaults.count, CommonDescriptors.INT_BOXED_NULL),
        tags = input.buffered(TAGS, props.tags, defaults.tags, TREE_TAGS_TYPE),
        points = input.buffered(POINTS, props.points, defaults.points, TREE_POINTS_TYPE),
        align = input.buffered(ALIGN, props.align, defaults.align, TREE_ALIGN_TYPE),
        shadow = input.buffered(SHADOW, props.shadow, defaults.shadow, TREE_SHADOW_TYPE),
        outline = input.buffered(OUTLINE, props.outline, defaults.outline, TREE_OUTLINE_TYPE),
        extras = input.buffered(EXTRAS, props.extras, defaults.extras, TREE_EXTRAS_TYPE),
        label = input.buffered(LABEL, props.label, defaults.label, CommonDescriptors.STRING_NULL),
        ring = input.slot(RING, props.ring, defaults.ring, TREE_OUTLINE_TYPE),
      )
    }

  override fun changedMask(old: TreeProps, new: TreeProps, out: PropsMask) {
    if (old.title != new.title) out.set(TITLE)
    if (old.width != new.width) out.set(WIDTH)
    if (old.visible != new.visible) out.set(VISIBLE)
    if (old.count != new.count) out.set(COUNT)
    if (old.tags !== new.tags) out.set(TAGS)
    if (old.points !== new.points) out.set(POINTS)
    if (old.align != new.align) out.set(ALIGN)
    if (old.shadow != new.shadow) out.set(SHADOW)
    if (old.outline != new.outline) out.set(OUTLINE)
    if (old.extras !== new.extras) out.set(EXTRAS)
    if (old.label != new.label) out.set(LABEL)
    if (old.ring != new.ring) out.set(RING)
  }
}

/**
 * Props that React Native builds from `folly::dynamic` (Reanimated's UI-thread commits,
 * `setNativeProps`, animations) have no JavaScript runtime behind them. The codec reads them as plain
 * data: these tests commit the same props objects both ways, from the JS object and from a copy of it
 * as plain data, and what mounts must be the same.
 */
class ViewPropsTreeTest {
  companion object {
    init {
      ExpoHermes.ensureLoaded()
    }
  }

  private val runtime = HermesRuntime()
  private val codec = ViewPropsNatives.createCodec(TreePropsDecoder)
  private val handles = mutableListOf<Long>()

  @AfterTest
  fun tearDown() {
    handles.forEach(ViewPropsStage::release)
    ViewPropsNatives.destroyCodec(codec)
    runtime.close()
  }

  /** Commits [source] from plain data on top of [previous], as `cloneProps` does for dynamic raw props. */
  private fun commit(source: String, previous: Long = 0): Long =
    ViewPropsNatives.stageTreeForTesting(codec, runtime.evaluate("($source)"), previous).also {
      if (it != 0L) handles += it
    }

  /** The same commit from the JS object, which `cloneProps` stages for JSI raw props. */
  private fun commitJsi(source: String, previous: Long = 0): Long =
    ViewPropsNatives.stageForTesting(codec, runtime.evaluate("($source)"), previous).also {
      if (it != 0L) handles += it
    }

  private fun mount(handle: Long, mounted: MountedViewProps<TreeProps>? = null) =
    TreePropsDecoder.mount(handle, mounted)

  /** Both ways of staging a chain of commits end in equal props. */
  private fun assertSameAsJsi(vararg sources: String): TreeProps {
    var tree = 0L
    var jsi = 0L
    for (source in sources) {
      tree = commit(source, tree).takeIf { it != 0L } ?: tree
      jsi = commitJsi(source, jsi).takeIf { it != 0L } ?: jsi
    }
    val fromTree = mount(tree)!!.newProps
    assertEquals(mount(jsi)!!.newProps, fromTree)
    return fromTree
  }

  @Test
  fun `scalars and strings stage without a runtime`() {
    val props = assertSameAsJsi("{ title: 'Card', width: 12.5, visible: false, count: 3, label: 'x' }")

    assertEquals(TreeProps(title = "Card", width = 12.5, visible = false, count = 3, label = "x"), props)
  }

  @Test
  fun `a partial update keeps the other props`() {
    val first = commit("{ title: 'Card', width: 5, tags: ['a'] }")
    val mounted = mount(first)!!.new

    val second = commit("{ width: 7 }", first)
    val diff = mount(second, mounted)!!

    assertEquals(TreeProps(title = "Card", width = 7.0, tags = listOf("a")), diff.newProps)
    assertEquals(listOf("width"), diff.changedNames)
    // The values the update didn't set are shared, not copied.
    assertSame(mounted.props.tags, diff.newProps.tags)
  }

  @Test
  fun `null resets a prop to its default and a nullable scalar to null`() {
    val first = commit("{ title: 'Card', width: 5, count: 4, label: 'x' }")
    val mounted = mount(first)!!.new

    val diff = mount(commit("{ title: null, width: null, count: null, label: null }", first), mounted)!!

    assertEquals(TreeProps(), diff.newProps)
    assertEquals(listOf("title", "width", "count", "label"), diff.changedNames)
  }

  @Test
  fun `lists, primitives in lists, enums and maps match the JS path`() {
    val props = assertSameAsJsi(
      "{ tags: ['a', 'b'], points: [1, 2.5, -3], align: 'CENTER', extras: { one: 1, two: 2 } }",
    )

    assertEquals(listOf("a", "b"), props.tags)
    assertEquals(listOf(1.0, 2.5, -3.0), props.points)
    assertEquals(CardAlign.CENTER, props.align)
    assertEquals(mapOf("one" to 1, "two" to 2), props.extras)
  }

  @Test
  fun `records, with a tuple field and a nullable record, match the JS path`() {
    val props = assertSameAsJsi(
      "{ shadow: { color: 'red', radius: 4, offset: [1, 2], inset: true }," +
        " outline: { color: 'blue', radius: 1, offset: [0, 0], inset: false } }",
    )

    assertEquals(BoxShadow("red", 4.0, 1.0 to 2.0, true), props.shadow)
    assertEquals(BoxShadow("blue", 1.0, 0.0 to 0.0, false), props.outline)
  }

  @Test
  fun `a record or a nullable record can be reset`() {
    val first = commit("{ shadow: { color: 'red', radius: 4, offset: [1, 2], inset: true }, outline: null }")
    val mounted = mount(first)!!.new

    val diff = mount(commit("{ shadow: null }", first), mounted)!!

    assertEquals(TreeProps(), diff.newProps)
    assertNull(diff.newProps.outline)
  }

  @Test
  fun `a record that doesn't convert fails alone`() {
    val first = commit("{ title: 'Card' }")
    val mounted = mount(first)!!.new

    val second = commit(
      "{ shadow: { color: 'red', radius: 'wide', offset: [1, 2], inset: true }, width: 9 }",
      first,
    )
    val diff = mount(second, mounted)!!

    assertEquals(listOf("width"), diff.changedNames)
    assertEquals(BoxShadow("none", 0.0, 0.0 to 0.0, false), diff.newProps.shadow)
  }

  @Test
  fun `text in every encoding matches the JS path`() {
    // ASCII, two-byte, three-byte and four-byte (a surrogate pair) UTF-8, mixed.
    val props = assertSameAsJsi("{ title: 'Ünï ✓ 😀 — end', label: 'żółw', tags: ['', 'a😀', 'é'] }")

    assertEquals("Ünï ✓ 😀 — end", props.title)
    assertEquals("żółw", props.label)
    assertEquals(listOf("", "a😀", "é"), props.tags)
  }

  @Test
  fun `props that are not the view's own are not staged`() {
    assertEquals(0, commit("{ opacity: 0.5, testID: 'x' }"))
    assertEquals(TreeProps(title = "Card"), mount(commit("{ opacity: 0.5, title: 'Card' }"))!!.newProps)
  }

  @Test
  fun `a prop that cannot be staged without a runtime fails alone`() {
    val handle = commit("{ ring: { color: 'red', radius: 4, offset: [1, 2], inset: true }, title: 'Card', width: 3 }")

    // `ring` crosses as a JNI object, which a tree cannot make; the other props apply.
    assertEquals(TreeProps(title = "Card", width = 3.0), mount(handle)!!.newProps)
  }

  @Test
  fun `a value that doesn't convert changes nothing`() {
    val created = commit("{ title: 'Card' }")

    assertEquals(0, commit("{ width: 'not a number' }", created))
  }

  @Test
  fun `a commit staged from a tree builds on one staged from JS and the other way round`() {
    val fromJs = commitJsi("{ title: 'Card', tags: ['a'] }")
    val fromTree = commit("{ width: 3 }", fromJs)
    val backToJs = commitJsi("{ visible: false }", fromTree)

    assertEquals(
      TreeProps(title = "Card", tags = listOf("a"), width = 3.0, visible = false),
      mount(backToJs)!!.newProps,
    )
  }

  @Test
  fun `props that don't fit the bridge buffer fail instead of corrupting it`() {
    val created = commit("{ title: 'Card' }")

    // 40,000 doubles take 320 KB, over the bridge buffer. A tree has no slow mode, so the prop is
    // not applied and the others still are: the same commit from JS takes the slow mode instead.
    val handle = commit("{ points: Array.from({ length: 40000 }, (_, i) => i), width: 8 }", created)

    val props = mount(handle)!!.newProps
    assertEquals(8.0, props.width)
    assertEquals(emptyList(), props.points)
    assertEquals("Card", props.title)
  }
}

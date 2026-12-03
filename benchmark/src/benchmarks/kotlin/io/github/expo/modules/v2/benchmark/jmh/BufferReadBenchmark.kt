package io.github.expo.modules.v2.benchmark.jmh

import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.readDoubles
import io.github.expo.modules.v2.binary.readString
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import org.openjdk.jmh.annotations.OperationsPerInvocation

private const val READS = 1_000

/**
 * One value read back from a direct buffer, as a trampoline or converter reads its payload: kolibri's
 * own reader (`getString`, `getDoubleArray`) against the bridge's (`readString`, `readDoubles`), on
 * the same bytes. `case` is `kind/length`: an ASCII or UTF-16 string of that many units, or that
 * many doubles.
 *
 * The two differ little on HotSpot, which intrinsifies kolibri's JNI-backed bulk copies; this exists
 * for ART, where those copies and the `ThreadLocal` behind them dominate short values.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
class BufferReadBenchmark {
  @Param(
    "ascii/8",
    "ascii/32",
    "ascii/127",
    "ascii/128",
    "ascii/1024",
    "utf16/8",
    "utf16/64",
    "utf16/1024",
    "doubles/0",
    "doubles/8",
    "doubles/31",
    "doubles/256",
  )
  var case: String = ""

  // A value class can't be lateinit; the setup rewrites it.
  private var buf: BinaryBuffer = BinaryBuffer.allocate(1)
  private var doubles = false

  @Setup
  fun setUp() {
    val kind = case.substringBefore('/')
    val length = case.substringAfter('/').toInt()
    buf = BinaryBuffer.allocate(64 * 1024)
    when (kind) {
      "ascii" -> buf.putString("x".repeat(length))
      "utf16" -> buf.putString("ż".repeat(length))
      "doubles" -> buf.putDoubleArray(DoubleArray(length) { it * 0.5 })
      else -> error("unknown case: $case")
    }
    buf.limit = buf.position
    doubles = kind == "doubles"
  }

  private inline fun readAll(read: BinaryBuffer.() -> Any): Any {
    var last: Any = Unit
    for (i in 0 until READS) {
      buf.position = 0
      last = buf.read()
    }
    return last
  }

  @Benchmark
  @OperationsPerInvocation(READS)
  fun kolibri(): Any = if (doubles) readAll { getDoubleArray() } else readAll { getString() }

  @Benchmark
  @OperationsPerInvocation(READS)
  fun bridge(): Any = if (doubles) readAll { readDoubles(getInt()) } else readAll { readString() }
}

package io.github.expo.modules.v2.benchmark.jmh

import io.github.expo.kolibri.binary.BinaryBuffer
import io.github.expo.modules.v2.binary.writeDoubles
import io.github.expo.modules.v2.binary.writeString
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

private const val WRITES = 1_000

/**
 * One value written into a direct buffer, as a trampoline writes a result: kolibri's own writer
 * (`putString`, `putDoubles`) against the bridge's (`writeString`, `writeDoubles`). `case` is
 * `kind/length`, as in [BufferReadBenchmark].
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
class BufferWriteBenchmark {
  @Param(
    "ascii/8",
    "ascii/64",
    "utf16/8",
    "utf16/64",
    "utf16/127",
    "utf16/1024",
    "doubles/0",
    "doubles/8",
    "doubles/31",
    "doubles/256",
  )
  var case: String = ""

  private var buf: BinaryBuffer = BinaryBuffer.allocate(1)
  private var string = ""
  private var doubles = DoubleArray(0)
  private var isString = false

  @Setup
  fun setUp() {
    val kind = case.substringBefore('/')
    val length = case.substringAfter('/').toInt()
    buf = BinaryBuffer.allocate(64 * 1024)
    when (kind) {
      "ascii" -> string = "x".repeat(length)
      "utf16" -> string = "ż".repeat(length)
      "doubles" -> doubles = DoubleArray(length) { it * 0.5 }
      else -> error("unknown case: $case")
    }
    isString = kind != "doubles"
  }

  private inline fun writeAll(write: BinaryBuffer.() -> Unit): Int {
    for (i in 0 until WRITES) {
      buf.position = 0
      buf.write()
    }
    return buf.position
  }

  @Benchmark
  @OperationsPerInvocation(WRITES)
  fun kolibri(): Int = if (isString) writeAll { putString(string) } else writeAll { putDoubles(doubles) }

  @Benchmark
  @OperationsPerInvocation(WRITES)
  fun bridge(): Int = if (isString) writeAll { writeString(string) } else writeAll { writeDoubles(doubles) }
}

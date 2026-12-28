package io.github.expo.modules.v2.compiler.records

import beverc.Mirror

/*
 * The runtime's record types, as the templates and shapes in this package see them. The plugin is
 * not compiled against io.github.expo.modules.v2:api, so beverc resolves these by name in the
 * compilation the plugin runs in.
 */

@Mirror("io.github.expo.modules.v2.records.RecordCodec")
interface RecordCodecMirror<T> {
  val recordClass: Class<T>
  val schema: RecordSchemaMirror

  fun encode(value: T, writer: RecordWriterMirror)

  fun decode(reader: RecordReaderMirror): T
}

@Mirror("io.github.expo.modules.v2.records.RecordSchema")
interface RecordSchemaMirror

@Mirror("io.github.expo.modules.v2.records.RecordField")
interface RecordFieldMirror

@Mirror("io.github.expo.modules.v2.records.readers.RecordReader")
interface RecordReaderMirror

@Mirror("io.github.expo.modules.v2.records.writers.RecordWriter")
interface RecordWriterMirror

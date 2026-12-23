package app.anrune.core

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun temp(name: String, bytes: ByteArray): File =
    File.createTempFile("anrune", name).apply { deleteOnExit(); writeBytes(bytes) }

internal fun zip(name: String, vararg entries: Pair<String, ByteArray>): File =
    File.createTempFile("anrune", name).apply {
        deleteOnExit()
        ZipOutputStream(outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }

internal fun parse(file: File, name: String, sink: AssetSink = AssetSink { _, _ -> }) = BookParser.parse(file, name, sink = sink)

internal fun chapter(title: String, vararg text: String) = Chapter(title, 0, text.map { Block(BlockType.TEXT, it) })

internal val FB2 = """<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
<description><title-info><genre>sf</genre><author><first-name>Анна</first-name><last-name>Рунина</last-name></author>
<book-title>Север</book-title><lang>ru</lang><sequence name="Маяки" number="2"/>
<coverpage><image l:href="#c.png"/></coverpage></title-info></description>
<body><title><p>Север</p></title>
<section><title><p>Глава 1</p></title><p>Шёл <emphasis>мокрый</emphasis> снег<a l:href="#n1" type="note">[1]</a>.</p>
<section><p>Безымянная сцена.</p></section></section>
<section><title><p>Глава 2</p></title><p>Ночь.</p><image l:href="#c.png"/></section></body>
<body name="notes"><section id="n1"><title><p>1</p></title><p>Примечание о снеге.</p></section></body>
<binary id="c.png" content-type="image/png">iVBORw0KGgo=</binary></FictionBook>"""

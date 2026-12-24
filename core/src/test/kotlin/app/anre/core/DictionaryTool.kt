package app.anre.core

import java.io.File

/**
 * Собирает вложенный в приложение словарь: `статьи.txt формы.txt|- название описание.txt итог.adx`.
 * В статьях слово и толкование разделены табуляцией, в формах — форма и начальное слово.
 */
fun main(args: Array<String>) {
    val (texts, forms, name, about, out) = args
    val b = DictionaryBuilder(File(out).absoluteFile.parentFile)
    val known = HashSet<String>()
    File(texts).forEachLine { l -> val t = l.indexOf('\t'); if (t > 0) { known += dictionaryKey(l.take(t)); b.add(l.take(t), l.substring(t + 1).replace("\\n", "\n")) } }
    var n = 0
    if (forms != "-") File(forms).forEachLine { l ->
        val (f, w) = l.split('\t')
        val a = dictionaryKey(f); val z = dictionaryKey(w)
        if (z in known && a != z && Stemmer.stem(a) != Stemmer.stem(z)) { b.alias(f, w); n++ }
    }
    b.finish(File(out), name, File(about).readText().trim())
    println("$name: статей ${b.count}, форм $n, ${File(out).length() / 1024} КБ")
}

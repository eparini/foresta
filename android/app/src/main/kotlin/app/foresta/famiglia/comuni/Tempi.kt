package app.foresta.famiglia.comuni

/** "2:05", "1:02:05": a che punto di un audio, o quanto dura. */
fun tempo(secondi: Int): String {
    val ore = secondi / 3_600
    val minuti = secondi / 60 % 60
    val resto = (secondi % 60).toString().padStart(2, '0')
    return if (ore == 0) "$minuti:$resto" else "$ore:${minuti.toString().padStart(2, '0')}:$resto"
}

/** Per TalkBack, che "2:05" lo legge come un'ora: "2 minuti e 5 secondi" (DESIGN 8). */
fun tempoLetto(secondi: Int): String {
    fun parte(quanti: Int, uno: String, molti: String) = if (quanti == 0) null else "$quanti ${if (quanti == 1) uno else molti}"
    val parti = listOfNotNull(
        parte(secondi / 3_600, "ora", "ore"),
        parte(secondi / 60 % 60, "minuto", "minuti"),
        parte(secondi % 60, "secondo", "secondi"),
    )
    return if (parti.isEmpty()) "0 secondi" else elenco(parti)
}

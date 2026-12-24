package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.StrumentoChat
import java.io.IOException
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class FlussoSseTest {
    /** Arrivano [quanti] byte per volta. */
    private fun leggi(testo: String, quanti: Long = 1, massimoEvento: Long = 1_000, massimo: Long = 10_000): List<Pair<String, String>> {
        val fonte = object : ForwardingSource(Buffer().writeUtf8(testo)) {
            override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(byteCount, quanti))
        }
        val flusso = FlussoSse(fonte.buffer(), massimoEvento, massimo)
        return generateSequence { flusso.prossimo() }.map { it.nome to it.dati }.toList()
    }

    @Test
    fun `F-CHA-02 i pezzi si possono spezzare ovunque, anche dentro un carattere`() {
        val testo = "event: testo\ndata: {\"testo\":\"214,60 € è già 🌲\"}\n\nevent: fine\r\ndata: {}\r\n\r\n"
        val attesi = listOf("testo" to "{\"testo\":\"214,60 € è già 🌲\"}", "fine" to "{}")
        (1L..testo.encodeToByteArray().size).forEach { assertEquals("a $it byte", attesi, leggi(testo, it)) }
    }

    @Test
    fun `F-CHA-02 commenti, campi sconosciuti e righe vuote non sono eventi`() {
        assertEquals(
            listOf("message" to "a\nb", "testo" to "c"),
            leggi("\uFEFF: ciao\n\n\nid: 7\nretry: 10\ndata: a\ndata:b\n\nevent: ignorato\n\n: ancora\nevent:testo\ndata:c\n\n"),
        )
    }

    @Test
    fun `F-CHA-02 un evento rimasto a meta si scarta`() {
        assertEquals(listOf("testo" to "a"), leggi("event: testo\ndata: a\n\nevent: fine\ndata: b\n"))
        assertEquals(emptyList<Any>(), leggi("event: fine\ndata: b"))
    }

    @Test
    fun `F-CHA-02 una risposta senza fine non riempie la memoria`() {
        assertThrows(IOException::class.java) { leggi("data: " + "a".repeat(2_000), quanti = 100) }
        assertThrows(IOException::class.java) { leggi(("data: " + "a".repeat(400) + "\n").repeat(4), quanti = 100) }
        assertThrows(IOException::class.java) { leggi(": commento\n".repeat(2_000), quanti = 100) }
        assertEquals(1, leggi("data: " + "a".repeat(900) + "\n\n").size)
    }

    @Test
    fun `F-CHA-02 eventi, campi e valori sconosciuti sono tollerati`() {
        assertNull(eventoDi(EventoSse("umore", "non è nemmeno JSON")))
        assertEquals(EventoRisposta.Pezzo("a"), eventoDi(EventoSse("testo", """{"testo":"a","colore":"verde"}""")))
        assertEquals(EventoRisposta.Cerca(null), eventoDi(EventoSse("strumento", """{"strumento":"guarda_le_stelle"}""")))
        assertEquals(EventoRisposta.Cerca(StrumentoChat.cerca_contenuti), eventoDi(EventoSse("strumento", """{"strumento":"cerca_contenuti"}""")))
        assertEquals(EventoRisposta.Errore(CodiceErrore.errore_interno), eventoDi(EventoSse("errore", """{"codice":"mai_visto"}""")))
    }

    @Test
    fun `un evento noto ma illeggibile si riconosce`() {
        listOf("{}", "[]", "", "{\"testo\":").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { eventoDi(EventoSse("testo", it)) }
        }
    }
}

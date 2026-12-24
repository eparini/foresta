package app.foresta.dati

import app.foresta.contratto.models.CodiceErrore
import app.foresta.contratto.models.Colore
import app.foresta.contratto.models.Famiglia
import app.foresta.contratto.models.IconaArea
import app.foresta.contratto.models.Io
import app.foresta.contratto.models.ModificaMembro
import app.foresta.contratto.models.Problema
import app.foresta.contratto.models.Ruolo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatoJsonTest {
    @Test
    fun `campi e valori sconosciuti sono tollerati`() {
        val famiglia = FormatoJson.decodeFromString(
            Famiglia.serializer(),
            """
            {"id":"01JFRX0000000000000000000A","nome":"Casa nostra","motto":"nuovo campo",
             "membri":[{"id":"01JFRX0000000000000000000B","nome":"Ema","soprannomi":[],"colore":"corallo",
                        "haAccount":true,"ruolo":"ospite","fotoVersione":null,"etag":"\"1\"","eta":40}],
             "inviti":[],
             "aree":[{"id":"area-orto","nome":"Orto","icona":"pianta","archiviata":false,"protetta":false,"etag":"\"1\""}]}
            """,
        )
        assertEquals(Colore.bosco, famiglia.membri[0].colore)
        // Un ruolo sconosciuto non dà mai i comandi dell'amministratore.
        assertEquals(Ruolo.membro, famiglia.membri[0].ruolo)
        assertEquals(IconaArea.altro, famiglia.aree[0].icona)
    }

    @Test
    fun `un campo nullo si puo anche omettere`() {
        val io = FormatoJson.decodeFromString(
            Io.serializer(),
            """{"utenteId":"01JFRX0000000000000000000A","email":"paola@example.com","invitiRicevuti":[],"puoCreareFamiglia":false}""",
        )
        assertNull(io.membroId)
        assertNull(io.ruolo)
    }

    @Test
    fun `un codice di errore sconosciuto non impedisce di leggere il problema`() {
        val problema = FormatoJson.decodeFromString(Problema.serializer(), """{"title":"?","status":409,"codice":"mai_visto"}""")
        assertEquals(CodiceErrore.errore_interno, problema.codice)
    }

    @Test
    fun `una modifica contiene solo i campi cambiati`() {
        val corpo = FormatoJson.encodeToString(ModificaMembro.serializer(), ModificaMembro(colore = Colore.lilla))
        assertEquals("""{"colore":"lilla"}""", corpo)
    }
}

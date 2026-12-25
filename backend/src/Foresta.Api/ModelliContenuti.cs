using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

// Risposte sui contenuti, con gli schemi di contracts/openapi.yaml.

internal sealed record VistaCreato(VistaContenuto Contenuto, VistaCaricamento? Caricamento);

internal sealed record VistaCaricamento(string Url, string Metodo, IReadOnlyDictionary<string, string> Intestazioni, DateTimeOffset ScadeIl)
{
    public static VistaCaricamento Di(Caricamento c) => new(c.Url, HttpMethods.Put, c.Intestazioni, c.ScadeIl);
}

internal sealed record VistaPagina(IEnumerable<VistaSintesi> Voci, string? CursoreSuccessivo);

/// <summary>`ContenutoSintesi` nel contratto.</summary>
internal record VistaSintesi
{
    protected VistaSintesi(Documento<Contenuto> documento, Riferimenti riferimenti)
    {
        var c = documento.Valore;
        Id = c.Id;
        Categoria = c.Categoria;
        Stato = c.Stato;
        Titolo = c.Titolo;
        TipoDocumento = c.TipoDocumento;
        PersoneIds = c.PersoneIds;
        AreeIds = c.AreeIds;
        DataDocumento = c.DataDocumento;
        HaAnteprima = c.HaAnteprima;
        DomandaVerifica = c.DomandaVerifica is { } d
            ? new VistaDomanda(d.Id, d.Campo, d.Domanda, d.Opzioni.Where(o => !o.Valori.Any(riferimenti.NonAttivi.Contains)).Select(o => new VistaOpzione(o.Id, o.Etichetta)))
            : null;
        Elaborazione = new VistaElaborazione(c.Elaborazione.Passo, c.Elaborazione.RinviataAl, c.Elaborazione.Errore, c.Elaborazione.Incompleta);
        LottoId = c.LottoId;
        CreatoDa = VistaAutore.Di(c.CreatoDa, riferimenti.Nomi);
        CreatoIl = c.CreatoIl;
        EliminatoDa = c.EliminatoDa is { } autore ? VistaAutore.Di(autore, riferimenti.Nomi) : null;
        EliminatoIl = c.EliminatoIl;
        CancellazioneIl = c.EliminatoIl + Contenuto.PermanenzaCestino;
        Etag = documento.Etag;
    }

    public static VistaSintesi Di(Documento<Contenuto> documento, Riferimenti riferimenti) => new(documento, riferimenti);

    public string Id { get; }
    public Categoria Categoria { get; }
    public StatoContenuto Stato { get; }
    public string Titolo { get; }
    public TipoDocumento? TipoDocumento { get; }
    public IReadOnlyList<string> PersoneIds { get; }
    public IReadOnlyList<string> AreeIds { get; }
    public DateOnly? DataDocumento { get; }
    public bool HaAnteprima { get; }
    public VistaDomanda? DomandaVerifica { get; }
    public VistaElaborazione Elaborazione { get; }
    public string? LottoId { get; }
    public VistaAutore CreatoDa { get; }
    public DateTimeOffset CreatoIl { get; }
    public VistaAutore? EliminatoDa { get; }
    public DateTimeOffset? EliminatoIl { get; }
    public DateTimeOffset? CancellazioneIl { get; }
    public string Etag { get; }
}

internal sealed record VistaContenuto : VistaSintesi
{
    private VistaContenuto(Documento<Contenuto> documento, Riferimenti riferimenti, VistaCollegati collegati) : base(documento, riferimenti)
    {
        var c = documento.Valore;
        Origine = c.Origine;
        Riassunto = c.Riassunto;
        DataRiferimento = c.DataRiferimento;
        DatiEstratti = c.DatiEstratti;
        CampiCorretti = c.CampiCorretti;
        Testo = c.Testo;
        File = c.File is { } f
            ? new VistaFile(f.NomeOriginale, f.Mime, f.Byte, f.Pagine, f.DurataSecondi, c.Trascrivibile, FormatoFile.TestoRicercabile(f.Mime))
            : null;
        AggiornatoIl = c.AggiornatoIl;
        Collegati = collegati;
    }

    public static VistaContenuto Di(Documento<Contenuto> documento, Riferimenti riferimenti, VistaCollegati collegati) => new(documento, riferimenti, collegati);

    public Origine Origine { get; }
    public string? Riassunto { get; }
    public DateTimeOffset DataRiferimento { get; }
    public DatiEstratti DatiEstratti { get; }
    public IReadOnlyList<string> CampiCorretti { get; }
    public string? Testo { get; }
    public VistaFile? File { get; }
    public DateTimeOffset AggiornatoIl { get; }
    public VistaCollegati Collegati { get; }
}

internal sealed record VistaAutore(string MembroId, string Nome)
{
    public static VistaAutore Di(string membroId, IReadOnlyDictionary<string, string> nomi) => new(membroId, nomi.GetValueOrDefault(membroId, ""));
}

internal sealed record VistaFile(string NomeOriginale, string Mime, long Byte, int? Pagine, int? DurataSecondi, bool Trascrivibile, bool TestoRicercabile);

internal sealed record VistaTrascrizione(int DurataSecondi, IEnumerable<VistaBattuta> Battute)
{
    public static VistaTrascrizione Di(TestoAudio testo) => new(testo.DurataSecondi, testo.Battute.Select(b => new VistaBattuta(b.Secondo, b.Testo)));
}

internal sealed record VistaBattuta(int InizioSecondi, string Testo);

internal sealed record VistaElaborazione(PassoElaborazione? Passo, DateTimeOffset? RinviataAl, ErroreElaborazione? Errore, bool Incompleta);

/// <summary>Senza i valori da applicare: li conosce solo il server.</summary>
internal sealed record VistaDomanda(string Id, string Campo, string Domanda, IEnumerable<VistaOpzione> Opzioni);

internal sealed record VistaOpzione(string Id, string Etichetta);

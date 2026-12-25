using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foresta.Domain;

namespace Foresta.Application;

/// <summary>Divide un testo in frammenti (SPEC 8.2). Stesso testo, stessi frammenti.</summary>
public static class Frammentazione
{
    /// <summary>Da cambiare insieme alle regole di questa classe: il job rifà tutti i frammenti, un po' per volta.</summary>
    public const string Versione = "frammenti-3";

    /// <summary>
    /// [A] Circa 500 token e 80 di sovrapposizione: in italiano un token è in media poco più di 3 caratteri e mezzo.
    /// Anche nel caso peggiore, un ideogramma o un'emoji per carattere, un frammento resta sotto gli 8192 token.
    /// </summary>
    public const int Caratteri = 1800;
    public const int Sovrapposizione = 290;

    public sealed record Pezzo(int Ordine, int? Pagina, string Testo, string? Foglio, IReadOnlyList<int>? Secondi = null);

    /// <summary>Mai a cavallo di due pagine, mai a metà di una parola.</summary>
    public static IReadOnlyList<Pezzo> Dividi(TestoEstratto testo)
    {
        var pezzi = new List<Pezzo>();
        foreach (var pagina in testo.Pagine)
        {
            // Solo i PDF hanno pagine: per gli altri il numero è un foglio o la descrizione di un'immagine.
            int? numero = testo.PagineTotali is not null && pagina.Origine != OrigineTesto.Descrizione ? pagina.Numero : null;
            foreach (var (inizio, fine) in Dividi(pagina.Testo))
            {
                var parte = pagina.Testo[inizio..fine];
                if (Riscontri.CaratteriUtili(parte) > 0)
                {
                    pezzi.Add(new Pezzo(
                        pezzi.Count, numero, Cercabile(parte), pagina.Nome, testo.Secondi is { } secondi ? Battute.Secondi(pagina.Testo, secondi, inizio, fine) : null));
                }
            }
        }

        return pezzi;
    }

    /// <summary>
    /// Ciò che si sa di un contenuto senza testo, per esempio un audio non trascritto o una fotografia: è il suo solo frammento, così
    /// la chat lo trova.
    /// </summary>
    public static Pezzo Scheda(Contenuto contenuto) => new(0, null, Cercabile(string.Join('\n', new[]
    {
        Riscontri.Riga(contenuto.Titolo, 255),
        contenuto.TipoDocumento?.ToString().ToLowerInvariant(),
        contenuto.DataDocumento?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
        contenuto.Riassunto is { } riassunto ? Riscontri.Riga(riassunto, Caratteri / 2) : null,
    }.Where(r => !string.IsNullOrEmpty(r)))), null);

    /// <summary>
    /// La forma in cui stanno i frammenti e le parole da cercarci: la stessa lettera accentata si può scrivere in due
    /// modi, e così l'apostrofo. Gli accenti restano: "caffe" non trova "caffè".
    /// </summary>
    public static string Cercabile(string testo) => Riscontri.Composto(testo).Replace('\u2019', '\'').Replace('\u2018', '\'');

    /// <returns>Dove comincia e finisce ogni parte, senza gli spazi ai bordi.</returns>
    private static IEnumerable<(int Inizio, int Fine)> Dividi(string testo)
    {
        var inizio = 0;
        while (inizio < testo.Length)
        {
            var fine = inizio + Caratteri >= testo.Length ? testo.Length : Taglio(testo, inizio);
            var (da, a) = (inizio, fine);
            while (da < a && char.IsWhiteSpace(testo[da]))
            {
                da++;
            }

            while (a > da && char.IsWhiteSpace(testo[a - 1]))
            {
                a--;
            }

            yield return (da, a);
            if (fine == testo.Length)
            {
                yield break;
            }

            // Si riparte dall'inizio di una parola: chi cerca una parola la trova intera in un frammento.
            inizio = fine - Sovrapposizione;
            while (inizio < fine && !char.IsWhiteSpace(testo[inizio - 1]))
            {
                inizio++;
            }
        }
    }

    /// <summary>L'ultimo spazio, meglio se a fine riga. Una "parola" più lunga di mezzo frammento si spezza.</summary>
    private static int Taglio(string testo, int inizio)
    {
        var limite = inizio + Caratteri;
        var riga = testo.LastIndexOf('\n', limite, Caratteri / 4);
        if (riga > 0)
        {
            return riga;
        }

        for (var i = limite; i > inizio + (Caratteri / 2); i--)
        {
            if (char.IsWhiteSpace(testo[i]))
            {
                return i;
            }
        }

        return char.IsLowSurrogate(testo[limite]) ? limite - 1 : limite;
    }

    /// <summary>
    /// Ciò di cui si calcola il vettore: titolo, tipo e data danno contesto a un brano che da solo non dice di
    /// che documento fa parte. Per questo una loro correzione cambia il vettore, persone e aree no.
    /// </summary>
    public static string PerVettore(Contenuto contenuto, Pezzo pezzo)
    {
        var testo = new StringBuilder("Titolo: ").Append(Riscontri.Riga(contenuto.Titolo, 255));
        if (contenuto.TipoDocumento is { } tipo)
        {
            testo.Append("\nTipo: ").Append(tipo.ToString().ToLowerInvariant());
        }

        if (contenuto.DataDocumento is { } data)
        {
            testo.Append("\nData: ").Append(data.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        }

        if (pezzo.Foglio is not null)
        {
            testo.Append("\nFoglio: ").Append(pezzo.Foglio);
        }

        return testo.Append("\n\n").Append(pezzo.Testo).ToString();
    }

    public static string Impronta(string modello, string testo) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{modello}\n{testo}")));
}

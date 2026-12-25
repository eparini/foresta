using System.Globalization;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.Unicode;

namespace Foresta.Application;

public sealed record FonteScritta(string Id, int? Pagina, int? Secondo = null);

/// <summary>
/// La risposta della chat come la scrive il modello. Il testo viene per primo, così si può mostrare mentre arriva;
/// evidenza e fonti valgono solo dopo i controlli di <see cref="MotoreChat"/>.
/// </summary>
/// <param name="Voci">Identificativi di eventi e pagamenti usati.</param>
public sealed record RispostaScritta(string Testo, string? Evidenza, IReadOnlyList<FonteScritta> Fonti, IReadOnlyList<string>? Voci = null)
{
    private const int CaratteriMassimi = 20_000;

    /// <summary>
    /// Lettere accentate leggibili, ma virgolette, a capo e parentesi angolari sempre protetti: un documento non può
    /// uscire dalla stringa in cui sta (SPEC 8.6).
    /// </summary>
    internal static readonly JsonSerializerOptions Formato = new(JsonSerializerDefaults.Web)
    {
        Encoder = JavaScriptEncoder.Create(UnicodeRanges.All),
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
        NumberHandling = JsonNumberHandling.Strict,
    };

    /// <exception cref="RispostaNonValida" />
    public static RispostaScritta Leggi(string json)
    {
        RispostaScritta? letta;
        try
        {
            letta = JsonSerializer.Deserialize<RispostaScritta>(json, Formato);
        }
        catch (JsonException)
        {
            throw new RispostaNonValida("formato");
        }

        var testo = letta is null ? "" : Riscontri.Pulisci(letta.Testo).Trim();
        return Riscontri.CaratteriUtili(testo) == 0 || testo.Length > CaratteriMassimi || letta!.Fonti.Any(f => f is null) || letta.Voci?.Any(v => v is null) == true
            ? throw new RispostaNonValida("testo")
            : letta with { Testo = testo };
    }

    public string InJson() => JsonSerializer.Serialize(this, Formato);
}

/// <summary>
/// Estrae il testo dalla risposta mentre arriva. Se il JSON non comincia come previsto non mostra nulla: conta la
/// risposta intera, che lo sostituisce.
/// </summary>
public sealed class TestoInArrivo(Action<string> mostra)
{
    private const string Inizio = "{\"testo\":\"";

    private readonly StringBuilder attesa = new();
    private int letti;
    private bool finito;

    public void Aggiungi(string pezzo)
    {
        var pronto = new StringBuilder();
        foreach (var c in pezzo)
        {
            if (finito)
            {
                break;
            }

            if (letti < Inizio.Length)
            {
                // Tra i segni ci possono essere spazi.
                if (c == Inizio[letti])
                {
                    letti++;
                }
                else if (!char.IsWhiteSpace(c))
                {
                    finito = true;
                }

                continue;
            }

            attesa.Append(c);
            Decodifica(pronto);
        }

        // La prima metà di un'emoji aspetta la seconda.
        if (pronto.Length > 0 && char.IsHighSurrogate(pronto[^1]))
        {
            attesa.Insert(0, string.Create(CultureInfo.InvariantCulture, $"\\u{(int)pronto[^1]:x4}"));
            pronto.Length--;
        }

        if (pronto.Length > 0)
        {
            mostra(Riscontri.Pulisci(pronto.ToString()));
        }
    }

    private void Decodifica(StringBuilder pronto)
    {
        while (attesa.Length > 0)
        {
            var c = attesa[0];
            if (c == '"')
            {
                finito = true;
                return;
            }

            if (c != '\\')
            {
                pronto.Append(c);
                attesa.Remove(0, 1);
                continue;
            }

            var lunghezza = attesa.Length > 1 && attesa[1] == 'u' ? 6 : 2;
            if (attesa.Length < lunghezza)
            {
                return;
            }

            var sequenza = attesa.ToString(1, lunghezza - 1);
            attesa.Remove(0, lunghezza);
            if (sequenza[0] == 'u')
            {
                if (!ushort.TryParse(sequenza.AsSpan(1), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var codice))
                {
                    finito = true;
                    return;
                }

                pronto.Append((char)codice);
                continue;
            }

            pronto.Append(sequenza[0] switch { 'n' => '\n', 't' => '\t', 'r' => '\r', 'b' => '\b', 'f' => '\f', var altro => altro });
        }
    }
}

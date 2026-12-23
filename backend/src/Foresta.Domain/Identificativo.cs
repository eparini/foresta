using System.Security.Cryptography;

namespace Foresta.Domain;

/// <summary>ULID: 48 bit di tempo e 80 casuali, ordinabile come testo.</summary>
public static class Identificativo
{
    private const string Alfabeto = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    public const int Lunghezza = 26;

    public static string Nuovo(DateTimeOffset istante)
    {
        Span<byte> casuali = stackalloc byte[10];
        RandomNumberGenerator.Fill(casuali);
        var valore = (UInt128)(ulong)istante.ToUnixTimeMilliseconds();
        foreach (var b in casuali)
        {
            valore = (valore << 8) | b;
        }

        Span<char> testo = stackalloc char[Lunghezza];
        for (var i = Lunghezza - 1; i >= 0; i--)
        {
            testo[i] = Alfabeto[(int)(valore & 31)];
            valore >>= 5;
        }

        return new string(testo);
    }

    public static bool Valido(string? testo) =>
        testo is { Length: Lunghezza } && testo[0] <= '7' && testo.All(c => Alfabeto.Contains(c));
}

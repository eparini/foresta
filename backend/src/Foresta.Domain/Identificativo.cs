using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace Foresta.Domain;

/// <summary>ULID: 48 bit di tempo e 80 casuali, ordinabile come testo.</summary>
public static class Identificativo
{
    private const string Alfabeto = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    public const int Lunghezza = 26;
    private const int CaratteriTempo = 10;

    public static string Nuovo(DateTimeOffset istante)
    {
        Span<byte> casuali = stackalloc byte[10];
        RandomNumberGenerator.Fill(casuali);
        var valore = (UInt128)(ulong)istante.ToUnixTimeMilliseconds();
        foreach (var b in casuali)
        {
            valore = (valore << 8) | b;
        }

        return Scrivi(valore);
    }

    /// <summary>Sempre lo stesso identificativo per la stessa chiave. Non è ordinato nel tempo.</summary>
    public static string DaChiave(string chiave) =>
        Scrivi(BinaryPrimitives.ReadUInt128BigEndian(SHA256.HashData(Encoding.UTF8.GetBytes(chiave))));

    /// <summary>Per un identificativo di <see cref="Nuovo"/>: è nato in quell'istante o prima, al millesimo di secondo.</summary>
    public static bool NatoEntro(string id, DateTimeOffset istante) =>
        string.CompareOrdinal(id, 0, Scrivi((UInt128)(ulong)istante.ToUnixTimeMilliseconds() << 80), 0, CaratteriTempo) <= 0;

    private static string Scrivi(UInt128 valore)
    {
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

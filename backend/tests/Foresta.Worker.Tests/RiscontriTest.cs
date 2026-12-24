using Foresta.Application;

namespace Foresta.Worker.Tests;

public class RiscontriTest
{
    [Fact]
    public void Un_testo_rovinato_si_ripulisce()
    {
        Assert.Equal("a\uFFFDb\n c", Riscontri.Pulisci("a\uD800b\n\0\u202E\u200Bc"));
        Assert.Equal("a b", Riscontri.Riga(" a \r\n b ", 10));
        Assert.Equal("abc…", Riscontri.Riga("abcdefgh", 4));
        Assert.Equal("ab…", Riscontri.Riga("ab😀cdefgh", 4));
    }

    [Fact] // Se sparissero, "12" e "84,30" su due righe diventerebbero 1284,30
    public void I_separatori_di_riga_e_di_pagina_restano_separatori() =>
        Assert.Equal("a\nb\nc\nd\ne f", Riscontri.Pulisci("a\rb\r\nc\fd\u0085e\u0001f"));

    [Fact]
    public void Maiuscole_accenti_spazi_e_apostrofi_non_contano() =>
        Assert.Equal("l'e gia \"si\" - 8#", Riscontri.Normalizza(" L’È \t GIÀ\n«sì» – 8¹"));
}

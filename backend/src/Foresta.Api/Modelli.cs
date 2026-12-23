using Foresta.Application;
using Foresta.Domain;

namespace Foresta.Api;

// Schemi di contracts/openapi.yaml, con gli stessi nomi dove non si confondono con il dominio.

internal sealed record AccessoGoogle(string IdToken);

internal sealed record CorpoRefresh(string RefreshToken);

internal sealed record NuovaFamiglia(string Nome, string NomeMembro, Colore Colore, IReadOnlyList<string>? AreeIniziali = null);

internal sealed record NuovoMembro(string Nome, Colore Colore, IReadOnlyList<string>? Soprannomi = null);

internal sealed record ModificaMembro(
    string? Nome = null, IReadOnlyList<string>? Soprannomi = null, Colore? Colore = null, Ruolo? Ruolo = null);

internal sealed record NuovoInvito(string Email, string? MembroId = null, string? Nome = null, Colore? Colore = null);

internal sealed record NuovaArea(string Nome);

internal sealed record ModificaArea(string? Nome = null, bool? Archiviata = null);

internal sealed record OrdineAree(IReadOnlyList<string> AreeIds);

internal sealed record VistaSessione(string TokenAccesso, DateTimeOffset ScadeIl, string RefreshToken, DateTimeOffset RefreshScadeIl);

internal sealed record VistaIo(
    string UtenteId, string Email, string? MembroId, Ruolo? Ruolo, IEnumerable<VistaInvitoRicevuto> InvitiRicevuti, bool PuoCreareFamiglia);

internal sealed record VistaInvitoRicevuto(
    string Id, string FamigliaNome, string InvitatoDa, IEnumerable<VistaPersona> Membri, DateTimeOffset ScadeIl)
{
    public static VistaInvitoRicevuto Di(InvitoRicevuto i) => new(
        i.Invito.Id, i.FamigliaNome, i.InvitatoDa, i.Membri.Select(m => new VistaPersona(m.Nome, m.Colore)), i.Invito.ScadeIl);
}

internal sealed record VistaPersona(string Nome, Colore Colore);

internal sealed record VistaFamiglia(
    string Id, string Nome, IEnumerable<VistaMembro> Membri, IEnumerable<VistaInvito> Inviti, IEnumerable<VistaArea> Aree)
{
    public static VistaFamiglia Di(Nucleo n, bool amministratore) => new(
        n.Famiglia.Id,
        n.Famiglia.Nome,
        n.Membri.Select(VistaMembro.Di),
        n.Inviti.Select(i => VistaInvito.Di(i, amministratore)),
        n.Aree.Select(VistaArea.Di));
}

internal sealed record VistaMembro(
    string Id, string Nome, IReadOnlyList<string> Soprannomi, Colore Colore, bool HaAccount, Ruolo? Ruolo, string? FotoVersione, string Etag)
{
    public static VistaMembro Di(Documento<Membro> d) => new(
        d.Valore.Id, d.Valore.Nome, d.Valore.Soprannomi, d.Valore.Colore, d.Valore.UtenteId is not null, d.Valore.Ruolo, d.Valore.FotoVersione, d.Etag);
}

internal sealed record VistaInvito(string Id, string Nome, Colore Colore, string? Email, string? MembroId, DateTimeOffset ScadeIl)
{
    public static VistaInvito Di(Invito i, bool amministratore) =>
        new(i.Id, i.Nome, i.Colore, amministratore ? i.Email : null, i.MembroId, i.ScadeIl);
}

internal sealed record VistaArea(string Id, string Nome, IconaArea Icona, bool Archiviata, bool Protetta, string Etag)
{
    public static VistaArea Di(Documento<Area> d) =>
        new(d.Valore.Id, d.Valore.Nome, d.Valore.Icona, d.Valore.Archiviata, d.Valore.Protetta, d.Etag);
}

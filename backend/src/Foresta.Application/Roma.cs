namespace Foresta.Application;

/// <summary>Le date del contratto sono giorni di Roma, gli istanti salvati sono in UTC.</summary>
public static class Roma
{
    private static readonly TimeZoneInfo Fuso = TimeZoneInfo.FindSystemTimeZoneById("Europe/Rome");

    public static DateTimeOffset InizioDi(DateOnly giorno)
    {
        var locale = giorno.ToDateTime(TimeOnly.MinValue);
        return new DateTimeOffset(locale, Fuso.GetUtcOffset(locale)).ToUniversalTime();
    }

    public static DateOnly Giorno(DateTimeOffset istante) => DateOnly.FromDateTime(Locale(istante).DateTime);

    public static DateTimeOffset Locale(DateTimeOffset istante) => TimeZoneInfo.ConvertTime(istante, Fuso);
}

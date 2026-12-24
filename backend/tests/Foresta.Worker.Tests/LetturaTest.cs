using System.Diagnostics;
using System.IO.Compression;
using System.IO.Pipes;
using System.Text;
using DocumentFormat.OpenXml;
using DocumentFormat.OpenXml.Packaging;
using DocumentFormat.OpenXml.Spreadsheet;
using Foresta.Application;
using Foresta.Domain;
using Foresta.Prove;
using Foresta.Worker.Lettura;
using W = DocumentFormat.OpenXml.Wordprocessing;

namespace Foresta.Worker.Tests;

/// <summary>SPEC 8.2 e 14: ogni formato, file corrotti e file ostili. Tutto inventato.</summary>
public class LetturaTest
{
    private static readonly LetturaIsolata Isolata = new(new LimitiLettura());

    private static Task<TestoLocale> Leggi(string mime, byte[] dati, ILetturaLocale? lettura = null) =>
        (lettura ?? Isolata).Leggi(mime, new MemoryStream(dati), TestContext.Current.CancellationToken);

    private static async Task Rifiutato(ErroreElaborazione errore, string mime, byte[] dati, ILetturaLocale? lettura = null) =>
        Assert.Equal(errore, (await Assert.ThrowsAsync<FileNonLeggibile>(() => Leggi(mime, dati, lettura))).Errore);

    [Fact]
    public async Task Un_pdf_digitale_si_legge_pagina_per_pagina()
    {
        var letto = await Leggi(FormatoFile.Pdf, Documenti.Pdf(Documenti.Bolletta, ["Seconda pagina con dei dettagli"]));
        Assert.Equal((2, 0), (letto.PagineTotali, letto.DaRiconoscere.Count));
        Assert.Equal([1, 2], letto.Pagine.Select(p => p.Numero));
        Assert.Contains("Totale da pagare: 84,30 euro", letto.Pagine[0].Testo);
        Assert.Contains("Seconda pagina", letto.Pagine[1].Testo);
    }

    [Fact]
    public async Task Un_pdf_senza_testo_va_all_ocr()
    {
        var letto = await Leggi(FormatoFile.Pdf, Documenti.Pdf([], []));
        Assert.Equal([1, 2], letto.DaRiconoscere);
    }

    [Fact] // F-CAT-06
    public async Task Protetto_e_illeggibile_sono_errori_distinti()
    {
        await Rifiutato(ErroreElaborazione.FileProtetto, FormatoFile.Pdf, Documenti.PdfProtetto());
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Pdf, "%PDF-1.7 non è un pdf"u8.ToArray());
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Pdf, []);

        byte[] ole = [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, .. new byte[500]];
        await Rifiutato(ErroreElaborazione.FileProtetto, FormatoFile.Docx, [.. ole, .. Encoding.Unicode.GetBytes("EncryptedPackage")]);
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Xlsx, ole);
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Docx, "PK\u0003\u0004rotto"u8.ToArray());
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Docx, Zip(("altro.txt", "x"u8.ToArray())));
        await Rifiutato(ErroreElaborazione.FileIlleggibile, "application/x-ignoto", [1, 2, 3]);
    }

    [Fact]
    public async Task Un_docx_conserva_intestazione_e_tabelle()
    {
        var letto = await Leggi(FormatoFile.Docx, Word());
        Assert.Equal("Scuola Inventata\nCircolare numero 12\nQuota\t25,00 euro\n", Assert.Single(letto.Pagine).Testo);
        Assert.Null(letto.PagineTotali);
    }

    private static byte[] Word()
    {
        using var dati = new MemoryStream();
        using (var word = WordprocessingDocument.Create(dati, WordprocessingDocumentType.Document))
        {
            var parte = word.AddMainDocumentPart();
            parte.Document = new W.Document(new W.Body(
                Paragrafo("Circolare numero 12"),
                new W.Table(new W.TableRow(new W.TableCell(Paragrafo("Quota")), new W.TableCell(Paragrafo("25,00 euro"))))));
            parte.AddNewPart<HeaderPart>().Header = new W.Header(Paragrafo("Scuola Inventata"));
        }

        return dati.ToArray();

        static W.Paragraph Paragrafo(string testo) => new(new W.Run(new W.Text(testo)));
    }

    [Fact]
    public async Task Un_xlsx_conserva_fogli_intestazioni_date_e_importi()
    {
        var pagina = Assert.Single((await Leggi(FormatoFile.Xlsx, Foglio("46402"))).Pagine);
        Assert.Equal("Rate 2027", pagina.Nome);
        Assert.Equal("Spese condominio\nVoce\tScadenza\tImporto\nVoce: Pulizie\tScadenza: 15/01/2027\tImporto: 84,30\n", pagina.Testo);
    }

    [Fact] // Gli stessi giorni contati dal 1904, come faceva Excel per Mac
    public async Task Un_xlsx_con_il_calendario_1904_ha_le_date_giuste()
    {
        Assert.Contains("Scadenza: 15/01/2027", Assert.Single((await Leggi(FormatoFile.Xlsx, Foglio("44940", dal1904: true))).Pagine).Testo);
        Assert.Contains("Scadenza: 2958000", Assert.Single((await Leggi(FormatoFile.Xlsx, Foglio("2958000", dal1904: true))).Pagine).Testo);
    }

    private static byte[] Foglio(string scadenza, bool dal1904 = false)
    {
        using var dati = new MemoryStream();
        using (var excel = SpreadsheetDocument.Create(dati, SpreadsheetDocumentType.Workbook))
        {
            var libro = excel.AddWorkbookPart();
            libro.Workbook = new Workbook(new WorkbookProperties { Date1904 = dal1904 }, new Sheets());
            libro.AddNewPart<WorkbookStylesPart>().Stylesheet = new Stylesheet(
                new NumberingFormats(new NumberingFormat { NumberFormatId = 170, FormatCode = "#,##0.00 [$€-410]" }),
                new CellFormats(new CellFormat(), new CellFormat { NumberFormatId = 14 }, new CellFormat { NumberFormatId = 170 }));
            var foglio = libro.AddNewPart<WorksheetPart>();
            foglio.Worksheet = new Worksheet(new SheetData(
                new Row(Testo("A1", "Spese condominio")),
                new Row(Testo("A2", "Voce"), Testo("C2", "Scadenza"), Testo("D2", "Importo")),
                new Row(Testo("A3", "Pulizie"), Numero("C3", scadenza, 1), Numero("D3", "84.299999999999997", 2))));
            libro.Workbook.Sheets!.Append(new Sheet { Name = "Rate 2027", SheetId = 1, Id = libro.GetIdOfPart(foglio) });
        }

        return dati.ToArray();

        static Cell Testo(string dove, string testo) => new(new InlineString(new Text(testo))) { CellReference = dove, DataType = CellValues.InlineString };
        static Cell Numero(string dove, string valore, uint stile) => new(new CellValue(valore)) { CellReference = dove, StyleIndex = stile };
    }

    [Fact]
    public async Task Un_txt_si_legge_in_ogni_codifica()
    {
        const string testo = "Perché costa 5 €";
        var windows = CodePagesEncodingProvider.Instance.GetEncoding(1252)!;
        foreach (var dati in new[] { Encoding.UTF8.GetBytes(testo), [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(testo)], [0xFF, 0xFE, .. Encoding.Unicode.GetBytes(testo)], [0xFE, 0xFF, .. Encoding.BigEndianUnicode.GetBytes(testo)], windows.GetBytes(testo) })
        {
            Assert.Equal(testo, Assert.Single((await Leggi(FormatoFile.Testo, dati)).Pagine).Testo);
        }

        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Testo, [65, 0, 66]);
    }

    [Fact]
    public async Task Le_bombe_di_compressione_si_rifiutano()
    {
        var zeri = new byte[210 * 1024 * 1024];
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Xlsx, Zip(("xl/workbook.xml", zeri)));

        // Un flusso di pagina che si espande a 2 GB: supera la memoria concessa e cade solo il figlio.
        using var compresso = new MemoryStream();
        using (var zlib = new ZLibStream(compresso, CompressionLevel.Fastest, leaveOpen: true))
        {
            for (var i = 0; i < 10; i++)
            {
                zlib.Write(zeri);
            }
        }

        var flusso = Encoding.Latin1.GetString(compresso.ToArray());
        var bomba = Documenti.PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R >>",
            $"<< /Length {flusso.Length} /Filter /FlateDecode >>\nstream\n{flusso}\nendstream");
        await Rifiutata_o_senza_testo(bomba);
    }

    [Fact]
    public async Task Strutture_annidate_o_circolari_non_fermano_il_worker()
    {
        var annidato = string.Concat(Enumerable.Repeat("[", 200_000)) + string.Concat(Enumerable.Repeat("]", 200_000));
        await Rifiutata_o_senza_testo(Documenti.PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", $"<< /Type /Pages /Kids {annidato} /Count 1 >>"));
        await Rifiutata_o_senza_testo(Documenti.PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [2 0 R] /Count 1 >>"));
        await Rifiutata_o_senza_testo(Documenti.PdfGrezzo("", "<< /Type /Catalog /Pages 2 0 R >>", "2 0 R"));
        await Rifiutata_o_senza_testo(Documenti.PdfGrezzo("/Prev 9", "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [] /Count 1000000000 >>"));
    }

    /// <summary>Conta che la lettura finisca, senza portare con sé il processo delle prove.</summary>
    private static async Task Rifiutata_o_senza_testo(byte[] dati)
    {
        try
        {
            Assert.All((await Leggi(FormatoFile.Pdf, dati)).Pagine, p => Assert.Equal(0, Riscontri.CaratteriUtili(p.Testo)));
        }
        catch (FileNonLeggibile)
        {
            // Va bene anche così.
        }
    }

    [Fact]
    public async Task Tempo_scaduto_e_troppo_testo()
    {
        await Rifiutato(ErroreElaborazione.FileIlleggibile, FormatoFile.Pdf, Documenti.Pdf(Documenti.Bolletta),
            new LetturaIsolata(new LimitiLettura { Tempo = TimeSpan.FromMilliseconds(1) }));

        var pochi = new LetturaLocale(new LimitiLettura { Caratteri = 30, Pagine = 2 });
        var letto = await Leggi(FormatoFile.Pdf, Documenti.Pdf(["Prima pagina di prova"], ["Seconda pagina di prova"], ["Terza"]), pochi);
        Assert.Equal((3, 2, 30, true), (letto.PagineTotali, letto.Pagine.Count, letto.Pagine.Sum(p => p.Testo.Length), letto.Incompleto));
        letto = await Leggi(FormatoFile.Testo, new byte[100].Select(_ => (byte)'a').ToArray(), pochi);
        Assert.Equal((30, true), (letto.Pagine[0].Testo.Length, letto.Incompleto));
    }

    [Fact] // Il modello deve sapere che manca un pezzo, qualunque sia il formato
    public async Task Un_documento_tagliato_risulta_incompleto()
    {
        (string Mime, byte[] Dati)[] documenti =
        [
            (FormatoFile.Pdf, Documenti.Pdf(Documenti.Bolletta)), (FormatoFile.Docx, Word()), (FormatoFile.Xlsx, Foglio("46402")), (FormatoFile.Testo, "Totale 84,30 euro"u8.ToArray()),
        ];
        foreach (var (mime, dati) in documenti)
        {
            Assert.False((await Leggi(mime, dati, new LetturaLocale(new LimitiLettura()))).Incompleto, mime);
            Assert.True((await Leggi(mime, dati, new LetturaLocale(new LimitiLettura { Caratteri = 10 }))).Incompleto, mime);
        }
    }

    [Fact]
    public void Il_processo_di_lettura_non_riceve_segreti()
    {
        const string segreto = "FORESTA_PROVA_SEGRETO";
        Environment.SetEnvironmentVariable(segreto, "inventato");
        try
        {
            var ammesse = new[] { "PATH", "SystemRoot", "TEMP", "TMP", "HOME", "DOTNET_ROOT", "LANG", "LD_LIBRARY_PATH", "DOTNET_GCHeapHardLimit", "DOTNET_gcServer", "DOTNET_DbgEnableMiniDump" };
            var avvio = Isolata.Avvio(FormatoFile.Pdf, Environment.ProcessId, TimeSpan.FromMinutes(1));
            Assert.Empty(avvio.Environment.Keys.Except(ammesse, StringComparer.OrdinalIgnoreCase));
        }
        finally
        {
            Environment.SetEnvironmentVariable(segreto, null);
        }
    }

    [Fact]
    public async Task Allo_scadere_del_tempo_il_processo_di_lettura_viene_fermato()
    {
        // Il file non arriva mai: il figlio resterebbe ad aspettarlo.
        var lettura = new LetturaIsolata(new LimitiLettura { Tempo = TimeSpan.FromSeconds(1) });
        var avvio = lettura.Avvio(FormatoFile.Pdf, Environment.ProcessId, TimeSpan.FromHours(1));
        using var figlio = Process.Start(avvio)!;
        using var mai = new AnonymousPipeServerStream(PipeDirection.In);
        await Assert.ThrowsAsync<FileNonLeggibile>(() => lettura.Esegui(figlio, mai, 1000, TestContext.Current.CancellationToken));
        await Finisce(figlio);
    }

    [Fact] // La memoria delle librerie native .NET non la limita
    public async Task Un_processo_di_lettura_che_occupa_troppa_memoria_si_ferma_da_solo()
    {
        var lettura = new LetturaIsolata(new LimitiLettura { ByteProcesso = 1024 });
        using var figlio = Process.Start(lettura.Avvio(FormatoFile.Pdf, Environment.ProcessId, TimeSpan.FromHours(1)))!;
        Assert.Equal('>', await Task.Run(figlio.StandardOutput.Read, TestContext.Current.CancellationToken));
        await Finisce(figlio);
    }

    [Fact]
    public async Task Senza_il_worker_il_processo_di_lettura_si_ferma_da_solo()
    {
        // Il padre finto è un altro processo di lettura, che si può fermare senza danni.
        using var padre = Process.Start(Isolata.Avvio(FormatoFile.Pdf, Environment.ProcessId, TimeSpan.FromHours(1)))!;
        using var orfano = Process.Start(Isolata.Avvio(FormatoFile.Pdf, padre.Id, TimeSpan.FromHours(1)))!;
        Assert.Equal('>', await Task.Run(orfano.StandardOutput.Read, TestContext.Current.CancellationToken));

        // Il tempo di mettersi a sorvegliare: se il padre morisse prima si proverebbe solo il caso più facile.
        await Task.Delay(TimeSpan.FromSeconds(2), TestContext.Current.CancellationToken);
        Assert.False(orfano.HasExited);
        padre.Kill();
        await Finisce(orfano);

        using var lento = Process.Start(Isolata.Avvio(FormatoFile.Pdf, Environment.ProcessId, TimeSpan.FromSeconds(1)))!;
        await Finisce(lento);
    }

    /// <summary>Un minuto è solo per non aspettare all'infinito se la prova fallisce.</summary>
    private static async Task Finisce(Process processo)
    {
        using var tempo = CancellationTokenSource.CreateLinkedTokenSource(TestContext.Current.CancellationToken);
        tempo.CancelAfter(TimeSpan.FromMinutes(1));
        try
        {
            await processo.WaitForExitAsync(tempo.Token);
        }
        finally
        {
            processo.Kill();
        }
    }

    [Fact]
    public async Task Se_il_processo_di_lettura_non_parte_la_colpa_non_e_del_file() =>
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Leggi(FormatoFile.Pdf, Documenti.Pdf(["x"]), new LetturaIsolata(new LimitiLettura { ByteMemoria = 1 })));

    [Fact]
    public async Task Un_annullamento_non_da_la_colpa_al_file()
    {
        using var annullato = new CancellationTokenSource();
        await annullato.CancelAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Isolata.Leggi(FormatoFile.Pdf, new MemoryStream(Documenti.Pdf(["x"])), annullato.Token));
    }

    private static byte[] Zip(params (string Nome, byte[] Dati)[] voci)
    {
        using var dati = new MemoryStream();
        using (var zip = new ZipArchive(dati, ZipArchiveMode.Create, leaveOpen: true))
        {
            foreach (var (nome, contenuto) in voci)
            {
                using var voce = zip.CreateEntry(nome).Open();
                voce.Write(contenuto);
            }
        }

        return dati.ToArray();
    }
}

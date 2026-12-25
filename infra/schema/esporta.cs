#:project ../../backend/src/Foresta.Infrastructure
#:property PublishAot=false
#:property RestorePackagesWithLockFile=false

// Scrive infra/cosmos.json dallo schema del codice (SchemaDatabase): il deploy crea proprio i contenitori e gli
// indici che il codice si aspetta. Dalla cartella principale: dotnet run infra/schema/esporta.cs
// Con --verifica non scrive e fallisce se il file è rimasto indietro: lo fa la CI.
using Foresta.Infrastructure.Cosmos;
using Microsoft.Azure.Cosmos;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

const string percorso = "infra/cosmos.json";
var semplici = SchemaDatabase.Contenitori(testoItaliano: false);
var conTesto = SchemaDatabase.Contenitori(testoItaliano: true).Single(c => c.Id == SchemaDatabase.Frammenti);
var schema = new JObject
{
    ["database"] = SchemaDatabase.Nome,
    ["contenitori"] = new JArray(semplici.Where(c => c.Id != SchemaDatabase.Frammenti).Select(Pulito)),
    ["frammenti"] = Pulito(semplici.Single(c => c.Id == SchemaDatabase.Frammenti)),
    ["frammentiTestoItaliano"] = Pulito(conTesto),
};
var testo = schema.ToString(Formatting.Indented).ReplaceLineEndings("\n") + "\n";
if (!args.Contains("--verifica"))
{
    File.WriteAllText(percorso, testo);
    return 0;
}

if (File.Exists(percorso) && File.ReadAllText(percorso).ReplaceLineEndings("\n") == testo)
{
    return 0;
}

Console.Error.WriteLine($"{percorso} non corrisponde a SchemaDatabase: dotnet run infra/schema/esporta.cs");
return 1;

static JObject Pulito(ContainerProperties contenitore)
{
    var json = JObject.FromObject(contenitore, new JsonSerializer { NullValueHandling = NullValueHandling.Ignore });

    // Senza, la chiave varrebbe solo per i primi 101 byte.
    json["partitionKey"]!["version"] = 2;
    if (json["indexingPolicy"] is JObject indici)
    {
        foreach (var vuoto in indici.Properties().Where(p => p.Value is JArray { Count: 0 }).ToList())
        {
            vuoto.Remove();
        }

        foreach (var incluso in indici["includedPaths"]!.OfType<JObject>())
        {
            incluso.Remove("indexes");
        }
    }

    return json;
}

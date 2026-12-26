// Come Azure: rifiuta i parametri che mancano o che il modello Bicep non conosce. Se tornano, li stampa su una riga.
import { readFileSync } from 'node:fs';
const [modello] = process.argv.slice(2);
const passati = JSON.parse(readFileSync(0, 'utf8')).parameters;
const righe = [...readFileSync(modello, 'utf8').matchAll(/^param (\w+) (.+?)\r?$/gm)];
const mancanti = righe.filter(([, nome, resto]) => !resto.includes(' = ') && !resto.endsWith('?') && !(nome in passati)).map(r => r[1]);
const ignoti = Object.keys(passati).filter(nome => !righe.some(r => r[1] === nome));
if (righe.length === 0 || mancanti.length || ignoti.length) {
  console.error(`ERROR: ${modello}: parametri mancanti [${mancanti}], sconosciuti [${ignoti}]`);
  process.exit(1);
}
process.stdout.write(JSON.stringify(passati));

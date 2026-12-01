// Regenerate the self-contained HTML that reviewers can open without a web server.
import { readFile, writeFile } from "node:fs/promises";

const directory = new URL("./", import.meta.url);
const read = (name, encoding) => readFile(new URL(name, directory), encoding);
let html = await read("auth-journeys.prototype.html", "utf8");

for (const match of [...html.matchAll(/<link rel="stylesheet" href="([\w.-]+\.css)">/g)]) {
  const css = await read(match[1], "utf8");
  html = html.replace(match[0], () => "<style>\n" + css + "\n</style>");
}
for (const match of [...html.matchAll(/<script src="([\w.-]+\.js)"><\/script>/g)]) {
  const js = await read(match[1], "utf8");
  if (/<\/script/i.test(js)) throw new Error("Cannot inline script " + match[1]);
  html = html.replace(match[0], () => "<script>\n" + js + "\n</script>");
}
const art = await read("review-security-art.webp");
if (!html.includes("review-security-art.webp")) throw new Error("Missing artwork reference");
html = html.replaceAll("review-security-art.webp", "data:image/webp;base64," + art.toString("base64"));
if (/<script\s+src=|<link\s+rel="stylesheet"/i.test(html)) throw new Error("External dependencies remain");
await writeFile(new URL("jauth-ui-review.html", directory), html.replace(/\r\n/g, "\n"), "utf8");

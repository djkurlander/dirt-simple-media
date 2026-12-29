import { build } from "esbuild";
import { createHash } from "node:crypto";
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = dirname(fileURLToPath(import.meta.url));
const srcDir = resolve(root, "src");
const distDir = resolve(root, "dist");

rmSync(distDir, { recursive: true, force: true });
mkdirSync(distDir, { recursive: true });

const bundlePath = resolve(distDir, "installer.bundle.js");
await build({
  entryPoints: [resolve(srcDir, "installer.js")],
  bundle: true,
  format: "esm",
  target: ["chrome100", "edge100"],
  minify: true,
  sourcemap: false,
  outfile: bundlePath,
});

const cssDest = resolve(distDir, "styles.css");
cpSync(resolve(srcDir, "styles.css"), cssDest);

const hashOf = (file) =>
  createHash("sha256").update(readFileSync(file)).digest("hex").slice(0, 10);

const jsHash = hashOf(bundlePath);
const cssHash = hashOf(cssDest);

const html = readFileSync(resolve(srcDir, "index.html"), "utf8")
  .replace("./installer.bundle.js", `./installer.bundle.js?v=${jsHash}`)
  .replace("./styles.css", `./styles.css?v=${cssHash}`);

writeFileSync(resolve(distDir, "index.html"), html, "utf8");
console.log(`Built web-installer/dist successfully (js=${jsHash}, css=${cssHash}).`);

import { build } from "esbuild";
import { cpSync, mkdirSync, rmSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = dirname(fileURLToPath(import.meta.url));
const srcDir = resolve(root, "src");
const distDir = resolve(root, "dist");

rmSync(distDir, { recursive: true, force: true });
mkdirSync(distDir, { recursive: true });

await build({
  entryPoints: [resolve(srcDir, "installer.js")],
  bundle: true,
  format: "esm",
  target: ["chrome100", "edge100"],
  minify: true,
  sourcemap: false,
  outfile: resolve(distDir, "installer.bundle.js"),
});

cpSync(resolve(srcDir, "index.html"), resolve(distDir, "index.html"));
cpSync(resolve(srcDir, "styles.css"), resolve(distDir, "styles.css"));

console.log("Built web-installer/dist successfully.");

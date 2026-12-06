#!/usr/bin/env node
// CLI: portable template JSON (or builtin:name) -> .mcstructure for Structure Block import.
// Works for Bedrock client worlds / Realms (no BDS needed): paste the file into the
// world save's "structures" folder (or import via Structure Block UI on the device).
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { opsToMcstructure, type PortableTemplate } from "./formats/mcstructure.js";

function resolveTemplate(arg: string): PortableTemplate {
  if (arg.startsWith("builtin:")) {
    const name = arg.slice("builtin:".length);
    const here = dirname(fileURLToPath(import.meta.url));
    const candidates = [
      resolve(process.cwd(), "java/core/src/main/resources/templates", name + ".json"),
      resolve(here, "../../java/core/src/main/resources/templates", name + ".json"),
      resolve(here, "../java/core/src/main/resources/templates", name + ".json"),
    ];
    for (const c of candidates) {
      try {
        return JSON.parse(readFileSync(c, "utf8")) as PortableTemplate;
      } catch {
        // try next
      }
    }
    throw new Error(`builtin template not found: ${name} (looked in ${candidates.join(", ")})`);
  }
  return JSON.parse(readFileSync(arg, "utf8")) as PortableTemplate;
}

const [src, out] = process.argv.slice(2);
if (!src || !out) {
  console.error("usage: node dist/mcstructure-cli.js <template.json|builtin:name> <out.mcstructure>");
  process.exit(2);
}
const tpl = resolveTemplate(src);
const buf = opsToMcstructure(tpl);
mkdirSync(dirname(resolve(out)), { recursive: true });
writeFileSync(out, buf);
const [min] = [tpl.bounds.min];
console.log(
  JSON.stringify({
    ok: true,
    template: tpl.name,
    out,
    bytes: buf.length,
    size: [
      tpl.bounds.max[0] - min[0] + 1,
      tpl.bounds.max[1] - min[1] + 1,
      tpl.bounds.max[2] - min[2] + 1,
    ],
    ops: tpl.ops.length,
  }),
);

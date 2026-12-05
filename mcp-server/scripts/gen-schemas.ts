import { z } from "zod";
import { mkdirSync, writeFileSync } from "node:fs";
import { TOOLS } from "../src/tools/schemas.js";

mkdirSync("schema/tools", { recursive: true });
for (const t of TOOLS) {
  writeFileSync(`schema/tools/${t.name}.json`,
    JSON.stringify(z.toJSONSchema(t.input), null, 2));
}
console.log(`wrote ${TOOLS.length} schemas`);

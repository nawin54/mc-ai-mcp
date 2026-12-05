// Guard: README.md (default/EN) must not contain Thai characters.
import { readFileSync } from "node:fs";

const text = readFileSync("README.md", "utf8");
const thai = text.match(/[\u0E00-\u0E7F]+/gu) ?? [];
if (thai.length > 0) {
  console.error(`README.md must be English-only; found Thai text: ${thai.slice(0, 3).join(", ")}`);
  process.exit(1);
}
console.log("README.md language check OK (English-only)");
